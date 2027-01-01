package com.talqaphone.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.ScaleAnimation;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TalqaPhone Unified Apple Obsidian Liquid-Glass Mobile Hub:
 * 1-tap switcher between "My Phone" (full offline/online twin of PC TalqaPhone)
 * and "My PC" (browse PC drives/folders, transfer files, and launch Live Remote PC Control).
 */
public class TalqaHubActivity extends Activity {
    private static final int MODE_PHONE = 0;
    private static final int MODE_PC = 1;

    private static final String SEC_HOME = "home";
    private static final String SEC_GALLERY = "gallery";
    private static final String SEC_DOWNLOADS = "downloads";
    private static final String SEC_DOCS = "docs";
    private static final String SEC_FILES = "files";
    private static final String SEC_CLEANER = "cleaner";
    private static final String SEC_APPS = "apps";
    private static final String SEC_PC_FILES = "pc_files";

    private static final int SORT_NEWEST = 0;
    private static final int SORT_OLDEST = 1;
    private static final int SORT_LARGEST = 2;
    private static final int SORT_NAME = 3;
    private static final int SORT_NAME_DESC = 4;

    private static final int VIEW_LIST = 0;
    private static final int VIEW_COMPACT = 1;
    private static final int VIEW_GRID = 2;
    private static final int VIEW_LARGE = 3;

    private static final int REQ_PICK_UPLOAD = 3001;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newFixedThreadPool(2);
    private final ExecutorService thumbExec = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(16 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };
    private final LruCache<String, Drawable> appIconCache = new LruCache<>(160);
    private final LruCache<String, Bitmap> pcWinIconCache = new LruCache<>(32);

    private int currentMode = MODE_PHONE;
    private String currentSection = SEC_HOME;
    private int viewMode = VIEW_GRID;
    private int sortMode = SORT_NEWEST;
    private String searchQuery = "";
    private String subFilter = "all";
    private boolean appsUserOnly = true;
    private String cleanerTab = "dups";

    private File currentLocalDir = Environment.getExternalStorageDirectory();
    private String currentPcDir = "";
    private String currentPcParent = "";
    private String pcName = "PC";
    private boolean pcOnline = false;
    private boolean pcIsCloud = false;

    private TalqaHubData.StorageStats cachedStats = null;
    private TalqaHubData.CleanerResult cachedCleaner = null;
    private TalqaHubData.PcRootsResult cachedPcRoots = null;
    private final List<TalqaHubData.PcWindow> cachedPcWindows = new ArrayList<>();
    private final List<TalqaHubData.PcAppShortcut> cachedPcApps = new ArrayList<>();
    private final List<TalqaHubData.FileItem> rawItems = new ArrayList<>();
    private final List<TalqaHubData.FileItem> shownItems = new ArrayList<>();
    private final List<DisplayRow> displayRows = new ArrayList<>();
    private boolean selectionMode = false;
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private boolean dragSelecting = false;
    private final List<String> dragVisualOrder = new ArrayList<>();
    private final Set<String> dragPreSelected = new LinkedHashSet<>();
    private int dragAnchorIdx = -1;
    private int dragLastIdx = -1;
    private boolean dragAddMode = true;
    private final List<String> clipPaths = new ArrayList<>();
    private String clipMode = ""; // "copy" | "cut"

    private LinearLayout rootLayout;
    private LinearLayout topBar;
    private FrameLayout wifiPill;
    private LiveWifiView liveWifiView;
    private LinearLayout topMenuBtn;
    private ImageView topMenuIco;
    private TextView topMenuTxt;
    private ImageView topMenuChev;
    private LinearLayout hubUpdateCard;
    private TextView hubUpdBadge;
    private TextView hubUpdDesc;
    private FrameLayout hubUpdProgWrap;
    private View hubUpdProgFill;
    private TextView hubUpdBtn;
    private String hubUpdVer = "";
    private String hubUpdUrl = "";
    private long lastGithubCheckAt = 0L;
    private int hubUpdCode = 0;
    private int dismissedUpdCode = -1;
    private volatile boolean hubUpdateChecking = false;
    private volatile boolean hubUpdateInstalling = false;
    private boolean pendingInstallPermRetry = false;
    private FrameLayout contentArea;

    // Phone Home & PC Home containers
    private static final int REQ_WEB_LOGIN_QR = 3099;
    private PullToRefreshLayout homePullRefresh;
    private volatile String activeWebSessionId = "";
    private LinearLayout activeWebSessionBanner;
    private ScrollView phoneHomeScroll;
    private LinearLayout phoneHomeBox;
    private ScrollView pcHomeScroll;
    private LinearLayout pcHomeBox;

    // Shared Section Explorer container (used for both Phone sections & PC folder browser)
    private LinearLayout explorerWrap;
    private TextView expTitle;
    private TextView expPathSub;
    private ImageView expSortBtn;
    private ImageView expViewBtn;
    private ImageView expAddBtn;
    private ImageView expUploadBtn;
    private HorizontalScrollView expCrumbScroll;
    private LinearLayout expCrumbRow;
    private EditText expSearchInput;
    private HorizontalScrollView expSubFilterScroll;
    private LinearLayout expSubFilterRow;
    private LinearLayout expPasteBar;
    private TextView expPasteBtn;
    private LinearLayout expCleanerHeaderCard;
    private LinearLayout expCleanerBanner;
    private TextView expCleanerSummary;
    private TextView expCleanerActionBtn;
    private TextView expEmptyTxt;
    private PullToRefreshLayout expPullRefresh;
    private DragSelectListView expListView;
    private ScrollView expAlbumsScroll;
    private LinearLayout expAlbumsContainer;
    private HorizontalScrollView expSelDock;
    private TextView expSelCount;
    private ImageView selBtnCopy;
    private ImageView selBtnCut;
    private ImageView selBtnTransfer;
    private ImageView selBtnShare;
    private ImageView selBtnDelete;
    private ImageView selBtnMore;
    private ImageView selBtnAll;
    private FileItemAdapter itemAdapter;
    private final List<TalqaHubData.AlbumItem> rawAlbums = new ArrayList<>();
    private TalqaHubData.AlbumItem activeGalleryAlbum = null;

    private TalqaTheme.Palette pal;
    private boolean appliedDark = true;
    private boolean appliedAr = false;
    private final java.util.concurrent.atomic.AtomicInteger dirLoadGen = new java.util.concurrent.atomic.AtomicInteger(0);
    private AlertDialog activeDialog = null;

    private boolean isAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private AlertDialog showDlg(AlertDialog.Builder b) {
        if (activeDialog != null) {
            try { activeDialog.dismiss(); } catch (Exception ignored) {}
        }
        activeDialog = b.show();
        return activeDialog;
    }

    private boolean isAr() {
        return TalqaTheme.isAr(this);
    }

    private String t(String en, String ar) {
        return TalqaTheme.t(this, en, ar);
    }

    private int dp(int v) {
        return TalqaTheme.dp(this, v);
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
        gd.setStroke(Math.max(1, dp(1)), Color.parseColor(strokeHex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private Drawable withRipple(Drawable bg, String rippleHex) {
        return TalqaTheme.ripple(bg, Color.parseColor(rippleHex));
    }

    private SfIconDrawable sfIcon(String name, int sizeDp, String hex) {
        return new SfIconDrawable(name, dp(sizeDp), Color.parseColor(hex), 1.75f, getResources().getDisplayMetrics().density);
    }

    private ImageView makeIconBtn(String icon, int boxDp, int iconDp, String colorHex, String bgHex, String strokeHex, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(sfIcon(icon, iconDp, colorHex));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        Drawable bg = strokeHex != null ? makeStrokeCard(bgHex, strokeHex, 99) : makeCard(bgHex, 99);
        iv.setBackground(withRipple(bg, pal != null && !pal.dark ? "#1A111827" : "#33FFFFFF"));
        iv.setOnClickListener(l);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        return iv;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pal = TalqaTheme.of(this);
        appliedDark = pal.dark;
        appliedAr = isAr();
        TalqaTheme.applyWindowBars(this, pal);
        TalqaTheme.applyLayoutDirection(this);
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) task.setExcludeFromRecents(false);
            }
        } catch (Exception ignored) {}

        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        pcName = prefs.getString("pc_name", "PC");

        buildUi();
        SmartMediaCompressor.ensureAutoWatcher(getApplicationContext());
        pcOnline = (TalqaServerService.getLiveLinkState() == TalqaLinkManager.STATE_CONNECTED);
        updateConnectionDot();
        switchMode(MODE_PHONE);
        refreshPhoneHomeAsync();
        refreshPcRootsAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (TalqaTheme.isDark(this) != appliedDark || TalqaTheme.isAr(this) != appliedAr) {
            recreate();
            return;
        }
        if (currentMode == MODE_PHONE && SEC_HOME.equals(currentSection)) {
            refreshPhoneHomeAsync();
        } else if (currentMode == MODE_PC && SEC_HOME.equals(currentSection)) {
            refreshPcRootsAsync();
        }
        pcOnline = (TalqaServerService.getLiveLinkState() == TalqaLinkManager.STATE_CONNECTED);
        updateConnectionDot();
        if (pendingInstallPermRetry) {
            pendingInstallPermRetry = false;
            if (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) {
                triggerHubPcUpdate();
            }
        }
        checkPcUpdateInHubAsync();
        SharedPreferences sp = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (sp.getBoolean("paired_ok", false)) {
            try {
                Intent svc = new Intent(this, TalqaServerService.class);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
                else startService(svc);
            } catch (Exception ignored) {}
            TalqaServerService.triggerFastReconnect();
            TalqaServerService.setStatusListener(new TalqaServerService.StatusListener() {
                @Override public void onLinkState(final int state, final String pcHost) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            boolean prev = pcOnline;
                            if (state == TalqaLinkManager.STATE_CONNECTED) {
                                pcOnline = true;
                                updateConnectionDot();
                                checkPcUpdateInHubAsync();
                                if (!prev && currentMode == MODE_PHONE && SEC_HOME.equals(currentSection)) {
                                    renderPhoneHome();
                                }
                                if ((currentMode == MODE_PC && SEC_HOME.equals(currentSection))
                                        || cachedPcRoots == null || !cachedPcRoots.ok) {
                                    refreshPcRootsAsync();
                                }
                            } else {
                                pcOnline = false;
                                updateConnectionDot();
                                if (prev || (currentMode == MODE_PC && SEC_HOME.equals(currentSection))) {
                                    if (currentMode == MODE_PC && SEC_HOME.equals(currentSection)) renderPcHome();
                                    else if (currentMode == MODE_PHONE && SEC_HOME.equals(currentSection)) renderPhoneHome();
                                }
                            }
                        }
                    });
                }
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onPause() {
        super.onPause();
        TalqaServerService.setStatusListener(null);
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (activeDialog != null) {
            try { activeDialog.dismiss(); } catch (Exception ignored) {}
            activeDialog = null;
        }
        if (activeSheetDialog != null) {
            try { activeSheetDialog.dismiss(); } catch (Exception ignored) {}
            activeSheetDialog = null;
        }
        try { thumbCache.evictAll(); } catch (Exception ignored) {}
        try { appIconCache.evictAll(); } catch (Exception ignored) {}
        try { ioExec.shutdownNow(); } catch (Exception ignored) {}
        try { thumbExec.shutdownNow(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (selectionMode || !selectedPaths.isEmpty()) {
            exitSelectionMode();
            return;
        }
        if (!SEC_HOME.equals(currentSection)) {
            if (SEC_FILES.equals(currentSection) || SEC_DOWNLOADS.equals(currentSection)) {
                File root = SEC_DOWNLOADS.equals(currentSection)
                        ? Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        : Environment.getExternalStorageDirectory();
                if (currentLocalDir != null && !currentLocalDir.equals(root) && currentLocalDir.getParentFile() != null) {
                    openLocalDir(currentLocalDir.getParentFile());
                    return;
                }
            } else if (SEC_GALLERY.equals(currentSection)) {
                if (activeGalleryAlbum != null) {
                    activeGalleryAlbum = null;
                    searchQuery = "";
                    if (expSearchInput != null) expSearchInput.setText("");
                    expTitle.setText(t("Gallery", "\u0627\u0644\u0645\u0639\u0631\u0636"));
                    if (expCrumbScroll != null) expCrumbScroll.setVisibility(View.GONE);
                    expSubFilterScroll.setVisibility(View.GONE);
                    expAddBtn.setVisibility(View.GONE);
                    expPathSub.setText(rawAlbums.size() + " " + t("albums", "\u0623\u0644\u0628\u0648\u0645"));
                    restoreLocationPrefs(VIEW_GRID, SORT_NEWEST);
                    applyViewMode();
                    return;
                }
            } else if (SEC_PC_FILES.equals(currentSection)) {
                if (currentPcParent != null && !currentPcParent.isEmpty()) {
                    openPcDir(currentPcParent);
                    return;
                }
            }
            goHome();
            return;
        }
        super.onBackPressed();
    }

    private boolean isPairedWithPc() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (!prefs.getBoolean("paired_ok", false)) return false;
        return !prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty();
    }

    private void openQrPairingSettings() {
        Intent i = new Intent(TalqaHubActivity.this, MainActivity.class);
        i.putExtra("open_settings", true);
        startActivity(i);
    }

    private void updateConnectionDot() {
        if (liveWifiView != null) {
            liveWifiView.setState(pcOnline, false, TalqaTheme.readWifiSignalLevel(this));
        }
        if (wifiPill != null && pal != null) {
            GradientDrawable bg = (!pal.dark && pcOnline)
                    ? TalqaTheme.calmActivePill(this, pal, 99)
                    : TalqaTheme.surfacePill(this, pal, 99);
            wifiPill.setBackground(TalqaTheme.ripple(bg, pal.ripple));
        }
    }

    private void checkPcUpdateInHubAsync() {
        if (hubUpdateChecking || hubUpdateInstalling || hubUpdateCard == null) return;
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String pcHost = prefs.getString("pc_host", "");
        final int pcPort = prefs.getInt("pc_port", 8780);
        hubUpdateChecking = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    final int myVerCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
                    int bestCode = 0;
                    String bestVer = "";
                    String bestUrl = "";

                    if (!pcHost.isEmpty()) {
                        try {
                            URL url = new URL("http://" + pcHost + ":" + pcPort + "/api/qr-info");
                            conn = (HttpURLConnection) url.openConnection();
                            conn.setConnectTimeout(2500);
                            conn.setReadTimeout(2500);
                            if (conn.getResponseCode() == 200) {
                                InputStream is = conn.getInputStream();
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                try {
                                    byte[] buf = new byte[4096];
                                    int rd;
                                    while ((rd = is.read(buf)) > 0) baos.write(buf, 0, rd);
                                } finally {
                                    try { is.close(); } catch (Exception ignored) {}
                                }
                                JSONObject obj = new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
                                int pcApkVer = obj.optInt("apkVersion", 0);
                                String pcAppVer = obj.optString("appVersion", "");
                                if (pcApkVer > bestCode) {
                                    bestCode = pcApkVer;
                                    bestVer = pcAppVer;
                                    bestUrl = "http://" + pcHost + ":" + pcPort + "/download/TalqaPhone.apk";
                                }
                            }
                        } catch (Exception ignored) {
                        } finally {
                            if (conn != null) {
                                conn.disconnect();
                                conn = null;
                            }
                        }
                    }

                    final String remoteUrl = prefs.getString("remote_url", "").trim();
                    final String edgeIp = prefs.getString("remote_edge_ip", "").trim();
                    final String token = prefs.getString("token", "").trim();

                    if (bestCode <= myVerCode && remoteUrl.startsWith("https://")) {
                        try {
                            String cleanRem = remoteUrl.endsWith("/") ? remoteUrl.substring(0, remoteUrl.length() - 1) : remoteUrl;
                            RemoteRendezvous.HttpResp rr = RemoteRendezvous.httpRequestWithDnsFallback(
                                    "GET", cleanRem + "/api/qr-info", edgeIp, token, null, null, 3500, 3500);
                            if (rr != null && rr.code == 200 && rr.body != null && rr.body.length > 0) {
                                JSONObject obj = new JSONObject(new String(rr.body, StandardCharsets.UTF_8));
                                int pcApkVer = obj.optInt("apkVersion", 0);
                                String pcAppVer = obj.optString("appVersion", "");
                                String ghApk = obj.optString("apkUrl", "");
                                if (pcApkVer > bestCode) {
                                    bestCode = pcApkVer;
                                    bestVer = pcAppVer;
                                    bestUrl = ghApk.startsWith("https://github.com/hmaki1993/TalqaPhone/")
                                            ? ghApk
                                            : (cleanRem + "/download/TalqaPhone.apk");
                                }
                            }
                        } catch (Exception ignored) {}
                    }

                    long nowMs = System.currentTimeMillis();
                    if (bestCode <= myVerCode && (nowMs - lastGithubCheckAt >= 300000L || lastGithubCheckAt == 0L)) {
                        lastGithubCheckAt = nowMs;
                        try {
                            URL ghUrl = new URL("https://raw.githubusercontent.com/hmaki1993/TalqaPhone/main/version.json?t=" + nowMs);
                            conn = (HttpURLConnection) ghUrl.openConnection();
                            conn.setConnectTimeout(5000);
                            conn.setReadTimeout(5000);
                            conn.setRequestProperty("User-Agent", "TalqaPhone/2.15");
                            if (conn.getResponseCode() == 200) {
                                InputStream is = conn.getInputStream();
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                try {
                                    byte[] buf = new byte[4096];
                                    int rd;
                                    while ((rd = is.read(buf)) > 0) baos.write(buf, 0, rd);
                                } finally {
                                    try { is.close(); } catch (Exception ignored) {}
                                }
                                JSONObject ghObj = new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
                                int ghCode = ghObj.optInt("versionCode", 0);
                                String ghVer = ghObj.optString("version", "");
                                String ghApkUrl = ghObj.optString("downloadUrl", "");
                                if (ghCode > bestCode && ghApkUrl.startsWith("https://github.com/hmaki1993/TalqaPhone/")) {
                                    bestCode = ghCode;
                                    bestVer = ghVer;
                                    bestUrl = ghApkUrl;
                                }
                            }
                        } catch (Exception ignored) {
                        } finally {
                            if (conn != null) {
                                conn.disconnect();
                                conn = null;
                            }
                        }
                    }

                    final int foundCode = bestCode;
                    final String foundVer = bestVer;
                    final String foundUrl = bestUrl;
                    if (foundCode > 0) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!isAlive() || hubUpdateCard == null) return;
                                if (foundCode > myVerCode && foundCode != dismissedUpdCode) {
                                    hubUpdCode = foundCode;
                                    hubUpdVer = foundVer;
                                    hubUpdUrl = foundUrl;
                                    hubUpdBadge.setText(foundVer.isEmpty() ? t("New", "جديد") : ("v" + foundVer));
                                    if (!hubUpdateInstalling) {
                                        hubUpdDesc.setText(t("New version is ready to install right away.", "إصدار أحدث جاهز للتثبيت فوراً."));
                                        hubUpdBtn.setText(t("Update Now", "تحديث الآن"));
                                        hubUpdBtn.setAlpha(1.0f);
                                    }
                                    hubUpdateCard.setVisibility(View.VISIBLE);
                                } else if (foundCode <= myVerCode) {
                                    hubUpdateCard.setVisibility(View.GONE);
                                }
                            }
                        });
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                    hubUpdateChecking = false;
                }
            }
        }).start();
    }

    private void triggerHubPcUpdate() {
        if (hubUpdateInstalling) return;
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String pcHost = prefs.getString("pc_host", "");
        final int pcPort = prefs.getInt("pc_port", 8780);
        final String downloadUrl = !hubUpdUrl.isEmpty()
                ? hubUpdUrl
                : (!pcHost.isEmpty() ? ("http://" + pcHost + ":" + pcPort + "/download/TalqaPhone.apk") : "");
        if (downloadUrl.isEmpty()) {
            Toast.makeText(this, t("Connect to PC or internet first", "اتصل بالكمبيوتر أو الإنترنت أولاً"), Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallPermRetry = true;
            Toast.makeText(this, t("Allow TalqaPhone to install updates once", "اسمح لـ TalqaPhone بتثبيت التحديثات مرة واحدة"), Toast.LENGTH_LONG).show();
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {}
            return;
        }

        hubUpdateInstalling = true;
        if (hubUpdProgWrap != null) hubUpdProgWrap.setVisibility(View.VISIBLE);
        if (hubUpdProgFill != null) {
            ViewGroup.LayoutParams lp = hubUpdProgFill.getLayoutParams();
            lp.width = dp(6);
            hubUpdProgFill.setLayoutParams(lp);
        }
        hubUpdBtn.setText(t("Downloading 0%", "جاري التحميل 0%"));
        hubUpdBtn.setAlpha(0.75f);
        hubUpdDesc.setText(t("Downloading TalqaPhone...", "جاري تحميل التحديث..."));

        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                InputStream is = null;
                FileOutputStream out = null;
                boolean launched = false;
                String errMsg = "";
                File updDir = new File(getCacheDir(), "updates");
                if (!updDir.exists()) //noinspection ResultOfMethodCallIgnored
                    updDir.mkdirs();
                File tmpFile = new File(updDir, "talqa-update.apk.tmp");
                File targetFile = new File(updDir, "talqa-update.apk");
                try {
                    if (tmpFile.exists()) //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                    if (targetFile.exists()) //noinspection ResultOfMethodCallIgnored
                        targetFile.delete();

                    String currentUrl = downloadUrl;
                    for (int redirects = 0; redirects < 6; redirects++) {
                        URL url = new URL(currentUrl);
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(30000);
                        conn.setRequestProperty("User-Agent", "TalqaPhone/2.15");
                        int code = conn.getResponseCode();
                        if (code == HttpURLConnection.HTTP_MOVED_TEMP
                                || code == HttpURLConnection.HTTP_MOVED_PERM
                                || code == HttpURLConnection.HTTP_SEE_OTHER
                                || code == 307
                                || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            conn = null;
                            if (loc == null || loc.isEmpty()) {
                                throw new Exception("Invalid redirect location");
                            }
                            currentUrl = new URL(url, loc).toString();
                            continue;
                        }
                        if (code != 200) {
                            throw new Exception("HTTP " + code);
                        }
                        break;
                    }
                    if (conn == null) {
                        throw new Exception("Too many redirects");
                    }
                    final long total = conn.getContentLengthLong();
                    is = conn.getInputStream();
                    out = new FileOutputStream(tmpFile);

                    byte[] buf = new byte[65536];
                    long done = 0;
                    long lastUiTs = 0;
                    int rd;
                    while ((rd = is.read(buf)) > 0) {
                        out.write(buf, 0, rd);
                        done += rd;
                        long now = System.currentTimeMillis();
                        if (now - lastUiTs >= 60 || (total > 0 && done >= total)) {
                            lastUiTs = now;
                            final int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : 50;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!isAlive() || hubUpdBtn == null) return;
                                    hubUpdBtn.setText(t("Downloading ", "جاري التحميل ") + pct + "%");
                                    if (hubUpdProgWrap != null && hubUpdProgFill != null && hubUpdProgWrap.getWidth() > 0) {
                                        ViewGroup.LayoutParams lp = hubUpdProgFill.getLayoutParams();
                                        lp.width = Math.max(dp(6), (hubUpdProgWrap.getWidth() * pct) / 100);
                                        hubUpdProgFill.setLayoutParams(lp);
                                    }
                                }
                            });
                        }
                    }

                    if (done <= 10000 || (total > 0 && done != total)) {
                        throw new Exception("Incomplete download");
                    }

                    out.flush();
                    out.close();
                    out = null;

                    if (!tmpFile.renameTo(targetFile)) {
                        throw new Exception("Failed to prepare update file");
                    }

                    final Uri apkUri = ApkFileProvider.getUpdateUriForFile(TalqaHubActivity.this, targetFile);
                    if (apkUri == null) {
                        throw new Exception("Failed to create install URI");
                    }
                    launched = true;

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            hubUpdateInstalling = false;
                            if (!isAlive() || hubUpdateCard == null) return;
                            hubUpdBtn.setText(t("Install Now", "تثبيت الآن"));
                            hubUpdBtn.setAlpha(1.0f);
                            hubUpdDesc.setText(t("Tap Update in the system prompt to finish.", "اضغط تحديث في النافذة الظاهرة لإتمام التثبيت."));
                            try {
                                Intent installIntent = new Intent(Intent.ACTION_VIEW);
                                installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                                installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(installIntent);
                            } catch (Exception e) {
                                hubUpdDesc.setText(e.getMessage() != null ? e.getMessage() : "Install prompt failed");
                            }
                        }
                    });
                } catch (Exception e) {
                    errMsg = e.getMessage() != null ? e.getMessage() : "Download failed";
                } finally {
                    if (out != null) try { out.close(); } catch (Exception ignored) {}
                    if (is != null) try { is.close(); } catch (Exception ignored) {}
                    if (conn != null) conn.disconnect();
                    if (!launched && tmpFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                    }
                }

                if (!launched) {
                    final String finalErr = errMsg;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            hubUpdateInstalling = false;
                            if (!isAlive() || hubUpdateCard == null) return;
                            if (hubUpdProgWrap != null) hubUpdProgWrap.setVisibility(View.GONE);
                            hubUpdBtn.setText(t("Retry Update", "إعادة المحاولة"));
                            hubUpdBtn.setAlpha(1.0f);
                            hubUpdDesc.setText(finalErr.isEmpty()
                                    ? t("Download failed — make sure PC & phone are on the same Wi-Fi.", "فشل التحميل — تأكد أن الهاتف والكمبيوتر على نفس الواي فاي.")
                                    : finalErr);
                        }
                    });
                }
            }
        }).start();
    }

    // ==================== BUILD UI ====================

    private void buildUi() {
        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(pal.bg);

        if (Build.VERSION.SDK_INT >= 20) {
            rootLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int top = insets.getSystemWindowInsetTop();
                    int bot = insets.getSystemWindowInsetBottom();
                    rootLayout.setPadding(0, top, 0, bot);
                    return insets;
                }
            });
        }

        // ─── Top Apple Obsidian Navigation Bar with 1-Tap Phone ⇄ PC Switcher ───
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(12), dp(14), dp(10));

        TextView brandTv = new TextView(this);
        TalqaTheme.applyBrandWordmark(this, brandTv, pal, 22f);
        LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btLp.setMarginEnd(dp(8));
        topBar.addView(brandTv, btLp);

        // Live Interactive Wi-Fi Status Pill (replaces static red dot, matches PC #connPill)
        wifiPill = new FrameLayout(this);
        liveWifiView = new LiveWifiView(this);
        liveWifiView.setLightMode(!pal.dark);
        liveWifiView.setColors(pal.accentBg, pal.warn, pal.muted);
        wifiPill.addView(liveWifiView, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        wifiPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!isPairedWithPc()) {
                    Toast.makeText(TalqaHubActivity.this,
                            t("Scan QR code on PC to connect", "\u0627\u0645\u0633\u062d \u0631\u0645\u0632 QR \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0644\u0644\u0627\u062a\u0635\u0627\u0644"),
                            Toast.LENGTH_SHORT).show();
                    openQrPairingSettings();
                    return;
                }
                updateConnectionDot();
                refreshPhoneHomeAsync();
                refreshPcRootsAsync();
                checkPcUpdateInHubAsync();
                Toast.makeText(TalqaHubActivity.this, t("Refreshing connection...", "\u062c\u0627\u0631\u064a \u062a\u062d\u062f\u064a\u062b \u0627\u0644\u0627\u062a\u0635\u0627\u0644..."), Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams wpLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        wpLp.setMarginEnd(dp(8));
        topBar.addView(wifiPill, wpLp);
        updateConnectionDot();

        // Unified Top iOS Pull-Down Menu Pill (Phone | PC | Theme | Language)
        topMenuBtn = new LinearLayout(this);
        topMenuBtn.setOrientation(LinearLayout.HORIZONTAL);
        topMenuBtn.setGravity(Gravity.CENTER_VERTICAL);
        topMenuBtn.setMinimumHeight(dp(34));
        topMenuBtn.setPadding(dp(12), dp(7), dp(10), dp(7));
        topMenuBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));

        topMenuIco = new ImageView(this);
        LinearLayout.LayoutParams tmiLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        topMenuBtn.addView(topMenuIco, tmiLp);

        topMenuTxt = new TextView(this);
        topMenuTxt.setTextColor(pal.textStrong);
        topMenuTxt.setTextSize(13f);
        topMenuTxt.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        LinearLayout.LayoutParams tmtLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tmtLp.setMarginStart(dp(7));
        tmtLp.setMarginEnd(dp(5));
        topMenuBtn.addView(topMenuTxt, tmtLp);

        topMenuChev = new ImageView(this);
        topMenuChev.setImageDrawable(TalqaTheme.icon(this, "chevron_down", 13, pal.muted));
        topMenuBtn.addView(topMenuChev, new LinearLayout.LayoutParams(dp(13), dp(13)));

        topMenuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTopIosMenu(topMenuBtn); }
        });
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mpLp.setMarginEnd(dp(8));
        topBar.addView(topMenuBtn, mpLp);

        ImageView settingsBtn = new ImageView(this);
        settingsBtn.setImageDrawable(TalqaTheme.icon(this, "settings", 18, pal.textStrong));
        settingsBtn.setScaleType(ImageView.ScaleType.CENTER);
        settingsBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        settingsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(TalqaHubActivity.this, MainActivity.class);
                i.putExtra("open_settings", true);
                startActivity(i);
            }
        });
        settingsBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        topBar.addView(settingsBtn);

        rootLayout.addView(topBar);

        // In-App Instant Update Card
        hubUpdateCard = new LinearLayout(this);
        hubUpdateCard.setOrientation(LinearLayout.VERTICAL);
        hubUpdateCard.setBackground(TalqaTheme.card(this, pal.card, 16));
        hubUpdateCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        hubUpdateCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams hucLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hucLp.setMargins(dp(16), dp(2), dp(16), dp(10));

        LinearLayout hucHead = new LinearLayout(this);
        hucHead.setOrientation(LinearLayout.HORIZONTAL);
        hucHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView hucTitle = new TextView(this);
        hucTitle.setText(t("Update Available", "تحديث جديد متاح"));
        hucTitle.setTextColor(pal.textStrong);
        hucTitle.setTextSize(14.5f);
        hucTitle.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        hucHead.addView(hucTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        hubUpdBadge = new TextView(this);
        hubUpdBadge.setText("v1.0");
        hubUpdBadge.setTextColor(pal.textStrong);
        hubUpdBadge.setTextSize(11f);
        hubUpdBadge.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        hubUpdBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        hubUpdBadge.setBackground(TalqaTheme.surfacePill(this, pal, 99));
        hucHead.addView(hubUpdBadge);

        TextView hucDismiss = new TextView(this);
        hucDismiss.setText("✕");
        hucDismiss.setTextColor(pal.muted);
        hucDismiss.setTextSize(13f);
        hucDismiss.setPadding(dp(8), dp(2), dp(4), dp(2));
        hucDismiss.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dismissedUpdCode = hubUpdCode;
                hubUpdateCard.setVisibility(View.GONE);
            }
        });
        hucHead.addView(hucDismiss);
        hubUpdateCard.addView(hucHead);

        hubUpdDesc = new TextView(this);
        hubUpdDesc.setText(t("New version is ready to install right away.", "إصدار أحدث جاهز للتثبيت فوراً."));
        hubUpdDesc.setTextColor(pal.muted);
        hubUpdDesc.setTextSize(12f);
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.topMargin = dp(4);
        hudLp.bottomMargin = dp(10);
        hubUpdateCard.addView(hubUpdDesc, hudLp);

        hubUpdProgWrap = new FrameLayout(this);
        View hubUpdProgTrack = new View(this);
        hubUpdProgTrack.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        hubUpdProgWrap.addView(hubUpdProgTrack, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));
        hubUpdProgFill = new View(this);
        hubUpdProgFill.setBackground(TalqaTheme.card(this, pal.accentBg, 99));
        hubUpdProgWrap.addView(hubUpdProgFill, new FrameLayout.LayoutParams(0, dp(6)));
        hubUpdProgWrap.setVisibility(View.GONE);
        LinearLayout.LayoutParams hupLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        hupLp.bottomMargin = dp(10);
        hubUpdateCard.addView(hubUpdProgWrap, hupLp);

        hubUpdBtn = new TextView(this);
        hubUpdBtn.setText(t("Update Now", "تحديث الآن"));
        hubUpdBtn.setTextColor(pal.accentText);
        hubUpdBtn.setTextSize(13f);
        hubUpdBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        hubUpdBtn.setGravity(Gravity.CENTER);
        hubUpdBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        hubUpdBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 12), pal.ripple));
        hubUpdBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerHubPcUpdate(); }
        });
        hubUpdateCard.addView(hubUpdBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootLayout.addView(hubUpdateCard, hucLp);

        // Main Content Frame
        contentArea = new FrameLayout(this);
        rootLayout.addView(contentArea, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout homeContainer = new FrameLayout(this);

        // 1) Phone Home Dashboard
        phoneHomeScroll = new ScrollView(this);
        phoneHomeScroll.setFillViewport(true);
        phoneHomeScroll.setVerticalScrollBarEnabled(true);
        phoneHomeScroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        if (Build.VERSION.SDK_INT >= 16) phoneHomeScroll.setScrollBarSize(dp(3));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable pThumb = makeCard(pal.dark ? "#40FFFFFF" : "#330F172A", 99);
            pThumb.setSize(dp(3), dp(36));
            phoneHomeScroll.setVerticalScrollbarThumbDrawable(pThumb);
        }
        phoneHomeBox = new LinearLayout(this);
        phoneHomeBox.setOrientation(LinearLayout.VERTICAL);
        phoneHomeBox.setPadding(dp(14), dp(4), dp(14), dp(26));
        phoneHomeScroll.addView(phoneHomeBox);
        homeContainer.addView(phoneHomeScroll);

        // 2) PC Home Dashboard
        pcHomeScroll = new ScrollView(this);
        pcHomeScroll.setFillViewport(true);
        pcHomeScroll.setVisibility(View.GONE);
        pcHomeScroll.setVerticalScrollBarEnabled(true);
        pcHomeScroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        if (Build.VERSION.SDK_INT >= 16) pcHomeScroll.setScrollBarSize(dp(3));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cThumb = makeCard(pal.dark ? "#40FFFFFF" : "#330F172A", 99);
            cThumb.setSize(dp(3), dp(36));
            pcHomeScroll.setVerticalScrollbarThumbDrawable(cThumb);
        }
        pcHomeBox = new LinearLayout(this);
        pcHomeBox.setOrientation(LinearLayout.VERTICAL);
        pcHomeBox.setPadding(dp(14), dp(4), dp(14), dp(26));
        pcHomeScroll.addView(pcHomeBox);
        homeContainer.addView(pcHomeScroll);

        homePullRefresh = new PullToRefreshLayout(this, pal);
        homePullRefresh.addContentAndOverlay(homeContainer);
        homePullRefresh.setScrollTarget(phoneHomeScroll);
        homePullRefresh.setOnRefreshListener(new Runnable() {
            @Override public void run() { triggerFullAppRefresh(homePullRefresh); }
        });
        contentArea.addView(homePullRefresh);

        // 3) Unified Section / File Explorer (Exact PC TalqaPhone Layout)
        explorerWrap = buildExplorerView();
        explorerWrap.setVisibility(View.GONE);
        contentArea.addView(explorerWrap);

        setContentView(rootLayout);
    }

    private void updateTopMenuLabel() {
        if (topMenuIco == null || topMenuTxt == null) return;
        boolean isPc = (currentMode == MODE_PC);
        topMenuIco.setImageDrawable(TalqaTheme.icon(this, isPc ? "display" : "phone", 15, pal.accentText));
        topMenuTxt.setText(isPc ? t("PC", "\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u064a") : t("Phone", "\u0645\u0648\u0628\u0627\u064a\u0644\u064a"));
    }

    private void showTopIosMenu(final View anchor) {
        try { anchor.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
        anchor.animate().scaleX(0.95f).scaleY(0.95f).setDuration(85)
                .withEndAction(new Runnable() {
                    @Override public void run() { anchor.animate().scaleX(1f).scaleY(1f).setDuration(120).start(); }
                }).start();

        final Dialog menuDlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        Window mw = menuDlg.getWindow();
        if (mw != null) {
            mw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            mw.setWindowAnimations(0);
            if (Build.VERSION.SDK_INT >= 21) {
                mw.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                mw.setStatusBarColor(Color.TRANSPARENT);
                mw.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        }

        final int[] aLoc = new int[2];
        anchor.getLocationOnScreen(aLoc);
        final int aW = anchor.getWidth();
        final int aH = anchor.getHeight();

        final FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.parseColor("#78000000"));
        backdrop.setAlpha(0f);

        final int cardW = dp(246);
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(TalqaTheme.strokeCard(this,
                pal.dark ? Color.parseColor("#F5121318") : pal.dialogBg, pal.line, 20));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setElevation(dp(20));
            card.setClipToOutline(true);
        }
        card.setClickable(true);
        card.setVisibility(View.INVISIBLE);

        final boolean[] closing = new boolean[]{ false };
        final Runnable dismissNoAct = new Runnable() {
            @Override public void run() {
                if (closing[0]) return;
                closing[0] = true;
                if (topMenuChev != null) topMenuChev.animate().rotation(0f).setDuration(150).start();
                backdrop.animate().alpha(0f).setDuration(150).start();
                card.animate().scaleX(0.22f).scaleY(0.12f).alpha(0f).translationY(-dp(10))
                        .setDuration(160)
                        .setInterpolator(new android.view.animation.AccelerateInterpolator(1.3f))
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                try { menuDlg.dismiss(); } catch (Exception ignored) {}
                            }
                        }).start();
            }
        };

        menuDlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) {
                if (topMenuChev != null) topMenuChev.animate().rotation(0f).setDuration(150).start();
            }
        });

        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissNoAct.run(); }
        });

        // Helper for iOS UIMenu row
        class MenuRowBuilder {
            LinearLayout make(String iconName, String title, String badgeTxt, boolean active, final Runnable action) {
                LinearLayout row = new LinearLayout(TalqaHubActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(13), dp(14), dp(13));
                row.setBackground(TalqaTheme.ripple(
                        active ? TalqaTheme.calmActivePill(TalqaHubActivity.this, pal, 0)
                               : TalqaTheme.card(TalqaHubActivity.this, Color.TRANSPARENT, 0),
                        pal.ripple));

                ImageView iv = new ImageView(TalqaHubActivity.this);
                iv.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, iconName, 17, active ? pal.accentText : pal.textSoft));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(18), dp(18));
                ilp.setMarginEnd(dp(12));
                row.addView(iv, ilp);

                TextView tv = new TextView(TalqaHubActivity.this);
                tv.setText(title);
                tv.setTextColor(active ? pal.textStrong : pal.text);
                tv.setTextSize(14f);
                tv.setTypeface(Typeface.create("sans-serif-medium", active ? Typeface.BOLD : Typeface.NORMAL));
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (badgeTxt != null && !badgeTxt.isEmpty()) {
                    TextView bt = new TextView(TalqaHubActivity.this);
                    bt.setText(badgeTxt);
                    bt.setTextColor(pal.accentText);
                    bt.setTextSize(12f);
                    bt.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    row.addView(bt);
                } else if (active) {
                    ImageView chk = new ImageView(TalqaHubActivity.this);
                    chk.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "check", 16, pal.accentText));
                    row.addView(chk, new LinearLayout.LayoutParams(dp(16), dp(16)));
                }

                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (closing[0]) return;
                        closing[0] = true;
                        if (topMenuChev != null) topMenuChev.animate().rotation(0f).setDuration(150).start();
                        backdrop.animate().alpha(0f).setDuration(150).start();
                        card.animate().scaleX(0.22f).scaleY(0.12f).alpha(0f).translationY(-dp(10))
                                .setDuration(160)
                                .setInterpolator(new android.view.animation.AccelerateInterpolator(1.3f))
                                .withEndAction(new Runnable() {
                                    @Override public void run() {
                                        try { menuDlg.dismiss(); } catch (Exception ignored) {}
                                        if (action != null) action.run();
                                    }
                                }).start();
                    }
                });
                return row;
            }
        }
        MenuRowBuilder rb = new MenuRowBuilder();

        // Group 1: Phone / PC
        card.addView(rb.make("phone", t("Phone", "\u0645\u0648\u0628\u0627\u064a\u0644\u064a"), null, currentMode == MODE_PHONE, new Runnable() {
            @Override public void run() { switchMode(MODE_PHONE); }
        }));
        View div1 = new View(this);
        div1.setBackgroundColor(pal.line);
        card.addView(div1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        card.addView(rb.make("display", t("PC", "\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u064a"), null, currentMode == MODE_PC, new Runnable() {
            @Override public void run() { switchMode(MODE_PC); }
        }));

        // iOS Section Separator
        View sep = new View(this);
        sep.setBackgroundColor(pal.dark ? Color.parseColor("#14FFFFFF") : Color.parseColor("#10111827"));
        card.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));

        // Group 2: Theme + Language
        card.addView(rb.make(pal.dark ? "sun" : "moon",
                pal.dark ? t("Light Mode", "\u0627\u0644\u0648\u0636\u0639 \u0627\u0644\u0641\u0627\u062a\u062d") : t("Dark Mode", "\u0627\u0644\u0648\u0636\u0639 \u0627\u0644\u062f\u0627\u0643\u0646"),
                pal.dark ? t("Dark", "\u062f\u0627\u0643\u0646") : t("Light", "\u0641\u0627\u062a\u062d"),
                false, new Runnable() {
                    @Override public void run() {
                        TalqaTheme.setDark(TalqaHubActivity.this, !pal.dark);
                        recreate();
                    }
                }));
        View div2 = new View(this);
        div2.setBackgroundColor(pal.line);
        card.addView(div2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        card.addView(rb.make("globe", t("Language", "\u0627\u0644\u0644\u063a\u0629"),
                isAr() ? "\u0627\u0644\u0639\u0631\u0628\u064a\u0629" : "English",
                false, new Runnable() {
                    @Override public void run() {
                        TalqaTheme.setLang(TalqaHubActivity.this, isAr() ? "en" : "ar");
                        recreate();
                    }
                }));

        final FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        clp.leftMargin = dp(14);
        clp.topMargin = dp(50);
        backdrop.addView(card, clp);

        menuDlg.setContentView(backdrop);
        menuDlg.show();

        if (topMenuChev != null) topMenuChev.animate().rotation(180f).setDuration(200).start();
        backdrop.animate().alpha(1f).setDuration(170).start();
        backdrop.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                if (Build.VERSION.SDK_INT >= 16) {
                    backdrop.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                } else {
                    backdrop.getViewTreeObserver().removeGlobalOnLayoutListener(this);
                }
                int[] bLoc = new int[2];
                backdrop.getLocationOnScreen(bLoc);
                int screenW = getResources().getDisplayMetrics().widthPixels;
                int exactTop = Math.max(dp(8), (aLoc[1] + aH + dp(5)) - bLoc[1]);
                int desiredLeft = isAr() ? aLoc[0] : (aLoc[0] + aW) - cardW;
                int exactLeft = Math.max(dp(12), Math.min(screenW - cardW - dp(12), desiredLeft - bLoc[0]));
                clp.leftMargin = exactLeft;
                clp.topMargin = exactTop;
                card.setLayoutParams(clp);

                float anchorCenterX = (aLoc[0] - bLoc[0]) + (aW * 0.5f);
                float pivotX = Math.max(dp(20), Math.min(cardW - dp(20), anchorCenterX - exactLeft));
                card.setPivotX(pivotX);
                card.setPivotY(0f);
                card.setScaleX(0.22f);
                card.setScaleY(0.10f);
                card.setTranslationY(-dp(12));
                card.setAlpha(0f);
                card.setVisibility(View.VISIBLE);

                android.view.animation.Interpolator spring = Build.VERSION.SDK_INT >= 21
                        ? new android.view.animation.PathInterpolator(0.20f, 1.18f, 0.32f, 1.0f)
                        : new android.view.animation.OvershootInterpolator(1.1f);
                card.animate().scaleX(1f).scaleY(1f).translationY(0f).alpha(1f)
                        .setDuration(270)
                        .setInterpolator(spring)
                        .start();
            }
        });
    }

    private void switchMode(int mode) {
        currentMode = mode;
        currentSection = SEC_HOME;
        updateTopMenuLabel();
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        explorerWrap.setVisibility(View.GONE);
        if (homePullRefresh != null) {
            homePullRefresh.setVisibility(View.VISIBLE);
            homePullRefresh.setScrollTarget(mode == MODE_PHONE ? phoneHomeScroll : pcHomeScroll);
        }
        phoneHomeScroll.setVisibility(mode == MODE_PHONE ? View.VISIBLE : View.GONE);
        pcHomeScroll.setVisibility(mode == MODE_PC ? View.VISIBLE : View.GONE);
        if (mode == MODE_PHONE) {
            renderPhoneHome();
            refreshPhoneHomeAsync();
        } else {
            renderPcHome();
            refreshPcRootsAsync();
        }
    }

    private void goHome() {
        exitSelectionMode();
        currentSection = SEC_HOME;
        activeGalleryAlbum = null;
        searchQuery = "";
        if (expSearchInput != null) expSearchInput.setText("");
        if (expAlbumsScroll != null) expAlbumsScroll.setVisibility(View.GONE);
        if (expCleanerHeaderCard != null) expCleanerHeaderCard.setVisibility(View.GONE);
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        explorerWrap.setVisibility(View.GONE);
        if (homePullRefresh != null) {
            homePullRefresh.setVisibility(View.VISIBLE);
            homePullRefresh.setScrollTarget(currentMode == MODE_PHONE ? phoneHomeScroll : pcHomeScroll);
        }
        phoneHomeScroll.setVisibility(currentMode == MODE_PHONE ? View.VISIBLE : View.GONE);
        pcHomeScroll.setVisibility(currentMode == MODE_PC ? View.VISIBLE : View.GONE);
    }

    private void triggerFullAppRefresh(final PullToRefreshLayout targetPull) {
        lastGithubCheckAt = 0L;
        dismissedUpdCode = -1;
        checkPcUpdateInHubAsync();
        TalqaServerService.triggerFastReconnect();
        if (currentMode == MODE_PHONE) {
            refreshPhoneHomeAsync();
        } else {
            refreshPcRootsAsync();
        }
        mainHandler.postDelayed(new Runnable() {
            @Override public void run() {
                if (isAlive() && targetPull != null) targetPull.finishRefreshing();
            }
        }, 950L);
    }

    // ==================== PHONE HOME DASHBOARD ====================

    private void refreshPhoneHomeAsync() {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.StorageStats stats = TalqaHubData.loadStorageStats(TalqaHubActivity.this);
                cachedStats = stats;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (currentMode == MODE_PHONE && SEC_HOME.equals(currentSection)) {
                            renderPhoneHome();
                        }
                    }
                });
            }
        });
    }

    private void renderPhoneHome() {
        phoneHomeBox.removeAllViews();

        // Instant StatFs storage calculation (0ms — never flashes "Calculating storage...")
        long totalBytes = cachedStats != null ? cachedStats.total : 0L;
        long freeBytes = cachedStats != null ? cachedStats.free : 0L;
        long usedBytes = cachedStats != null ? cachedStats.used : 0L;
        if (totalBytes <= 0L) {
            try {
                android.os.StatFs sf = new android.os.StatFs(Environment.getExternalStorageDirectory().getPath());
                totalBytes = TalqaHubData.roundAndroidStorageTotal(sf.getTotalBytes());
                freeBytes = sf.getAvailableBytes();
                usedBytes = Math.max(0L, totalBytes - freeBytes);
            } catch (Exception ignored) {}
        }

        // 1) Sleek Obsidian + Crimson Storage Header Card
        LinearLayout stCard = new LinearLayout(this);
        stCard.setOrientation(LinearLayout.VERTICAL);
        stCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        stCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.bottomMargin = dp(18);

        LinearLayout stTop = new LinearLayout(this);
        stTop.setOrientation(LinearLayout.HORIZONTAL);
        stTop.setGravity(Gravity.CENTER_VERTICAL);

        TextView devName = new TextView(this);
        devName.setText(Build.MODEL != null ? Build.MODEL : t("My Phone", "\u0645\u0648\u0628\u0627\u064a\u0644\u064a"));
        devName.setTextColor(pal.textStrong);
        devName.setTextSize(15.5f);
        devName.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        stTop.addView(devName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView freeBadge = new TextView(this);
        freeBadge.setText(totalBytes > 0 ? (TalqaHubData.fmtAndroidStorage(freeBytes, false) + " " + t("free", "\u0645\u062a\u0627\u062d")) : "...");
        freeBadge.setTextColor(pal.textSoft);
        freeBadge.setTextSize(12.5f);
        freeBadge.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
        stTop.addView(freeBadge);
        stCard.addView(stTop);

        FrameLayout barTrack = new FrameLayout(this);
        barTrack.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        if (Build.VERSION.SDK_INT >= 21) barTrack.setClipToOutline(true);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(9));
        barLp.topMargin = dp(12);
        barLp.bottomMargin = dp(10);

        float usedRatio = totalBytes > 0 ? Math.max(0.03f, Math.min(1f, (float) usedBytes / (float) totalBytes)) : 0f;
        int usedPct = Math.round(usedRatio * 100f);
        LinearLayout barFillRow = new LinearLayout(this);
        barFillRow.setOrientation(LinearLayout.HORIZONTAL);
        String sysHex = pal.dark ? "#E4E4E7" : "#71717A";
        if (usedRatio > 0f && cachedStats != null && totalBytes > 0) {
            long phB = Math.max(0L, cachedStats.photos);
            long vidB = Math.max(0L, cachedStats.videos);
            long docB = Math.max(0L, cachedStats.docs + cachedStats.audio);
            long othB = Math.max(0L, usedBytes - phB - vidB - docB);
            long[] catB = new long[]{ phB, vidB, docB, othB };
            String[] catHex = new String[]{ "#FF453A", "#FF9F0A", "#38BDF8", sysHex };
            float[] catW = new float[4];
            float sumW = 0f;
            for (int ci = 0; ci < 4; ci++) {
                if (catB[ci] > 0L) {
                    catW[ci] = Math.max(0.015f, (float) catB[ci] / (float) totalBytes);
                    sumW += catW[ci];
                }
            }
            if (sumW > 0f) {
                for (int ci = 0; ci < 4; ci++) {
                    if (catW[ci] > 0f) addBarSeg(barFillRow, (catW[ci] / sumW) * usedRatio, catHex[ci]);
                }
            } else {
                addBarSeg(barFillRow, usedRatio, sysHex);
            }
            if (usedRatio < 1f) {
                barFillRow.addView(new View(this), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - usedRatio));
            }
        } else if (usedRatio > 0f) {
            View fill = new View(this);
            fill.setBackground(TalqaTheme.card(this, Color.parseColor(pal.dark ? "#E4E4E7" : "#27272A"), 99));
            barFillRow.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, usedRatio));
            if (usedRatio < 1f) {
                barFillRow.addView(new View(this), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - usedRatio));
            }
        }
        barTrack.addView(barFillRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stCard.addView(barTrack, barLp);

        if (cachedStats != null && totalBytes > 0) {
            LinearLayout legendRow = new LinearLayout(this);
            legendRow.setOrientation(LinearLayout.HORIZONTAL);
            legendRow.setGravity(Gravity.CENTER_VERTICAL);
            legendRow.addView(makeLegendDot("#FF453A", t("Photos", "\u0635\u0648\u0631")));
            legendRow.addView(makeLegendDot("#FF9F0A", t("Videos", "\u0641\u064a\u062f\u064a\u0648")));
            legendRow.addView(makeLegendDot("#38BDF8", t("Docs", "\u0645\u0633\u062a\u0646\u062f\u0627\u062a")));
            legendRow.addView(makeLegendDot(sysHex, t("System", "\u0627\u0644\u0646\u0638\u0627\u0645")));
            LinearLayout.LayoutParams legLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            legLp.bottomMargin = dp(10);
            stCard.addView(legendRow, legLp);
        }

        LinearLayout stFoot = new LinearLayout(this);
        stFoot.setOrientation(LinearLayout.HORIZONTAL);
        stFoot.setGravity(Gravity.CENTER_VERTICAL);
        TextView usedLine = new TextView(this);
        usedLine.setText(totalBytes > 0
                ? (TalqaHubData.fmtAndroidStorage(usedBytes, false) + " / " + TalqaHubData.fmtAndroidStorage(totalBytes, true))
                : "");
        usedLine.setTextColor(pal.muted);
        usedLine.setTextSize(11.5f);
        stFoot.addView(usedLine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (totalBytes > 0) {
            TextView pctTv = new TextView(this);
            pctTv.setText(usedPct + "% " + t("used", "\u0645\u0633\u062a\u062e\u062f\u0645"));
            pctTv.setTextColor(pal.textSoft);
            pctTv.setTextSize(11.5f);
            pctTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
            stFoot.addView(pctTv);
        }
        stCard.addView(stFoot);
        phoneHomeBox.addView(stCard, scLp);

        String pcLiveSub = pcOnline
                ? t("Live", "\u0645\u062a\u0635\u0644")
                : (!isPairedWithPc()
                        ? t("Scan QR to pair", "\u0627\u0645\u0633\u062d QR \u0644\u0644\u0631\u0628\u0637")
                        : t("Offline", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644"));
        View pcLiveShortcut = makeFlatHomeRow(
                "display",
                t("PC Live Screen", "\u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0645\u0628\u0627\u0634\u0631"),
                pcLiveSub,
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (!isPairedWithPc()) {
                            openQrPairingSettings();
                            return;
                        }
                        startActivity(new Intent(TalqaHubActivity.this, RemotePcActivity.class));
                    }
                });
        LinearLayout.LayoutParams pcScLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcScLp.bottomMargin = dp(10);
        phoneHomeBox.addView(pcLiveShortcut, pcScLp);

        // 2) Files — Sleek Frameless Flat Rows (No Boxes)
        phoneHomeBox.addView(makeAccentSectionTitle(t("Files", "\u0627\u0644\u0645\u0644\u0641\u0627\u062a"), 0));

        java.text.NumberFormat nf = java.text.NumberFormat.getIntegerInstance(Locale.US);
        String galCnt = cachedStats != null ? nf.format(cachedStats.photoCount + cachedStats.videoCount) : "";
        String dlCnt = cachedStats != null ? nf.format(cachedStats.downloadCount) : "";
        String docCnt = cachedStats != null ? nf.format(cachedStats.docCount) : "";
        String appCnt = cachedStats != null ? nf.format(cachedStats.appCount) : "";

        phoneHomeBox.addView(makeFlatHomeRow("image", t("Gallery", "\u0627\u0644\u0645\u0639\u0631\u0636"), galCnt, new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_GALLERY); }
        }));
        addFlatDivider(phoneHomeBox);
        phoneHomeBox.addView(makeFlatHomeRow("download", t("Downloads", "\u0627\u0644\u062a\u0646\u0632\u064a\u0644\u0627\u062a"), dlCnt, new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_DOWNLOADS); }
        }));
        addFlatDivider(phoneHomeBox);
        phoneHomeBox.addView(makeFlatHomeRow("doc", t("Documents", "\u0627\u0644\u0645\u0633\u062a\u0646\u062f\u0627\u062a"), docCnt, new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_DOCS); }
        }));
        addFlatDivider(phoneHomeBox);
        phoneHomeBox.addView(makeFlatHomeRow("folder", t("All Files", "\u0643\u0644 \u0627\u0644\u0645\u0644\u0641\u0627\u062a"), "", new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_FILES); }
        }));

        // 3) Tools — Sleek Frameless Flat Rows
        phoneHomeBox.addView(makeAccentSectionTitle(t("Tools", "\u0627\u0644\u0623\u062f\u0648\u0627\u062a"), 16));

        phoneHomeBox.addView(makeFlatHomeRow("cleaner", t("Storage Cleaner", "\u0645\u0646\u0638\u0651\u0641 \u0627\u0644\u0645\u0633\u0627\u062d\u0629"), "", new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_CLEANER); }
        }));
        addFlatDivider(phoneHomeBox);
        SmartMediaCompressor.CompressStats cStats = SmartMediaCompressor.getStats(this);
        String cMeta = cStats.totalSavedBytes > 0
                ? (TalqaHubData.fmtBytes(cStats.totalSavedBytes) + " " + t("saved", "\u0645\u0648\u0641\u0631"))
                : ((cStats.autoPhotos || cStats.autoVideos) ? t("Auto ON", "\u062a\u0644\u0642\u0627\u0626\u064a") : "");
        phoneHomeBox.addView(makeFlatHomeRow("bolt", t("Smart Compressor", "\u0627\u0644\u0636\u063a\u0637 \u0627\u0644\u0630\u0643\u064a"), cMeta, new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(TalqaHubActivity.this, SmartCompressActivity.class));
            }
        }));
        addFlatDivider(phoneHomeBox);
        phoneHomeBox.addView(makeFlatHomeRow("apps", t("Apps (APK)", "\u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a"), appCnt, new View.OnClickListener() {
            @Override public void onClick(View v) { openPhoneSection(SEC_APPS); }
        }));
        addFlatDivider(phoneHomeBox);
        phoneHomeBox.addView(makeFlatHomeRow("scan", t("Scan Document", "\u0645\u0633\u062d \u0627\u0644\u0645\u0633\u062a\u0646\u062f\u0627\u062a"), "PDF", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(TalqaHubActivity.this, ScanDocActivity.class));
            }
        }));
    }

    private LinearLayout makeAccentSectionTitle(String title, int topMarginDp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp > 0 ? topMarginDp + 6 : 4);
        lp.bottomMargin = dp(8);
        lp.setMarginStart(dp(4));
        row.setLayoutParams(lp);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(pal.textStrong);
        tv.setTextSize(18f);
        tv.setLetterSpacing(-0.025f);
        tv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        row.addView(tv);
        return row;
    }

    private LinearLayout makeFlatHomeRow(String iconName, String title, String rightMeta, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(11), dp(6), dp(11));
        row.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 12), pal.ripple));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, iconName, 21, pal.accentText));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(28), dp(28));
        ilp.setMarginEnd(dp(14));
        row.addView(iv, ilp);

        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(pal.textStrong);
        t1.setTextSize(14.5f);
        t1.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(t1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightMeta != null && !rightMeta.isEmpty()) {
            TextView rm = new TextView(this);
            rm.setText(rightMeta);
            rm.setTextColor(pal.muted);
            rm.setTextSize(12.5f);
            LinearLayout.LayoutParams rmlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rmlp.setMarginEnd(dp(6));
            row.addView(rm, rmlp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(TalqaTheme.icon(this, "chevron_right", 14, pal.muted));
        row.addView(chev, new LinearLayout.LayoutParams(dp(14), dp(14)));

        row.setOnClickListener(l);
        return row;
    }

    private void addFlatDivider(LinearLayout parent) {
        View hair = new View(this);
        hair.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        hlp.setMarginStart(dp(48));
        hlp.setMarginEnd(dp(6));
        parent.addView(hair, hlp);
    }

    private void addBarSeg(LinearLayout bar, float weight, String hex) {
        View v = new View(this);
        v.setBackgroundColor(Color.parseColor(hex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        lp.setMarginEnd(dp(1));
        bar.addView(v, lp);
    }

    private LinearLayout makeLegendDot(String hex, String label) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        View d = new View(this);
        d.setBackground(makeCard(hex, 99));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.setMarginEnd(dp(4));
        l.addView(d, dlp);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(pal.muted);
        tv.setTextSize(10.5f);
        l.addView(tv);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l.setLayoutParams(lp);
        return l;
    }

    private TextView makeSectionTitle(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(pal.muted);
        tv.setTextSize(11f);
        tv.setLetterSpacing(0.06f);
        tv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(8);
        lp.setMarginStart(dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeBentoRow(View left, View right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l1.setMarginEnd(dp(9));
        row.addView(left, l1);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(right, l2);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(9);
        row.setLayoutParams(rlp);
        return row;
    }

    // ==================== PC HOME DASHBOARD ("MY PC IN YOUR POCKET") ====================

    private void refreshPcRootsAsync() {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.PcRootsResult res = TalqaHubData.fetchPcRoots(TalqaHubActivity.this);
                final List<TalqaHubData.PcWindow> wins = res.ok ? TalqaHubData.fetchPcWindows(TalqaHubActivity.this) : new ArrayList<TalqaHubData.PcWindow>();
                final boolean prevOnline = pcOnline;
                cachedPcRoots = res;
                pcOnline = res.ok;
                pcIsCloud = res.isCloud;
                if (res.pcName != null && !res.pcName.isEmpty()) pcName = res.pcName;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        cachedPcWindows.clear();
                        cachedPcWindows.addAll(wins);
                        cachedPcApps.clear();
                        updateConnectionDot();
                        if (currentMode == MODE_PC && SEC_HOME.equals(currentSection)) {
                            renderPcHome();
                        } else if (prevOnline != pcOnline && currentMode == MODE_PHONE && SEC_HOME.equals(currentSection)) {
                            renderPhoneHome();
                        }
                    }
                });
            }
        });
    }

    private void renderPcHome() {
        pcHomeBox.removeAllViews();

        // 1) Sleek Frameless-Header PC Control Card (matches Phone Home stCard)
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(TalqaTheme.card(this, pal.card, 18));
        hero.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = dp(18);

        LinearLayout hTop = new LinearLayout(this);
        hTop.setOrientation(LinearLayout.HORIZONTAL);
        hTop.setGravity(Gravity.CENTER_VERTICAL);

        ImageView pcIco = new ImageView(this);
        pcIco.setImageDrawable(TalqaTheme.icon(this, "display", 22, pcOnline ? pal.accentText : pal.muted));
        pcIco.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams piLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        piLp.setMarginEnd(dp(12));
        hTop.addView(pcIco, piLp);

        LinearLayout pcCol = new LinearLayout(this);
        pcCol.setOrientation(LinearLayout.VERTICAL);
        TextView nm = new TextView(this);
        nm.setText(pcName);
        nm.setTextColor(pal.textStrong);
        nm.setTextSize(15.5f);
        nm.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        nm.setSingleLine(true);
        pcCol.addView(nm);

        TextView st = new TextView(this);
        String stateStr = pcOnline
                ? (pcIsCloud ? t("Cloud Live · Encrypted 4G/5G", "\u0645\u062a\u0635\u0644 \u0633\u062d\u0627\u0628\u064a\u0627\u064b \u0648\u0645\u0634\u0641\u0651\u0631") : t("Connected · Local Wi-Fi", "\u0645\u062a\u0635\u0644 \u0639\u0628\u0631 \u0627\u0644\u0648\u0627\u064a \u0641\u0627\u064a"))
                : t("Offline \u00b7 PC unreachable", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644 \u00b7 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u063a\u064a\u0631 \u0645\u062a\u0627\u062d");
        st.setText(stateStr);
        st.setTextColor(pcOnline ? pal.textSoft : pal.muted);
        st.setTextSize(11.5f);
        pcCol.addView(st);
        hTop.addView(pcCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView refBtn = new ImageView(this);
        refBtn.setImageDrawable(TalqaTheme.icon(this, "refresh", 16, pal.muted));
        refBtn.setScaleType(ImageView.ScaleType.CENTER);
        refBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 99), pal.ripple));
        refBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(TalqaHubActivity.this, t("Refreshing PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u062f\u064a\u062b..."), Toast.LENGTH_SHORT).show();
                refreshPcRootsAsync();
            }
        });
        refBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        hTop.addView(refBtn);
        hero.addView(hTop);

        // Dual Primary Hero Buttons: [ Antigravity ] [ Live Screen ]
        LinearLayout heroBtns = new LinearLayout(this);
        heroBtns.setOrientation(LinearLayout.HORIZONTAL);

        TextView openAgyBtn = new TextView(this);
        openAgyBtn.setText("Antigravity");
        openAgyBtn.setTextColor(pal.accentText);
        openAgyBtn.setTextSize(13.5f);
        openAgyBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        openAgyBtn.setGravity(Gravity.CENTER);
        openAgyBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "cpu", 16, pal.accentText), null, null, null);
        openAgyBtn.setCompoundDrawablePadding(dp(7));
        openAgyBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        openAgyBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 14), pal.ripple));
        openAgyBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(TalqaHubActivity.this, AntigravityChatActivity.class));
            }
        });
        heroBtns.addView(openAgyBtn, weightLp(1f, 8));

        TextView openScreenBtn = new TextView(this);
        openScreenBtn.setText(t("Live Screen", "\u0634\u0627\u0634\u0629 \u0645\u0628\u0627\u0634\u0631"));
        openScreenBtn.setTextColor(pal.textStrong);
        openScreenBtn.setTextSize(13.5f);
        openScreenBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        openScreenBtn.setGravity(Gravity.CENTER);
        openScreenBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "display", 16, pal.textStrong), null, null, null);
        openScreenBtn.setCompoundDrawablePadding(dp(7));
        openScreenBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        openScreenBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 14), pal.ripple));
        openScreenBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(TalqaHubActivity.this, RemotePcActivity.class));
            }
        });
        heroBtns.addView(openScreenBtn, weightLp(1f, 0));

        LinearLayout.LayoutParams osLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        osLp.topMargin = dp(14);
        osLp.bottomMargin = dp(10);
        hero.addView(heroBtns, osLp);

        // Quick PC Controls Row: Wake | Lock | Privacy (Calm Dark/Light Pills)
        LinearLayout qRow = new LinearLayout(this);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        String qFg = pal.dark ? "#D4D4D8" : "#27272A";
        String qBg = pal.dark ? "#1A1C24" : "#ECEEF2";
        qRow.addView(makeSmallPcPill("bolt", t("Wake", "\u0625\u064a\u0642\u0627\u0638"), qFg, qBg, null, new View.OnClickListener() {
            @Override public void onClick(View v) { wakePcQuick(); }
        }), weightLp(1f, 7));
        qRow.addView(makeSmallPcPill("lock", t("Lock", "\u0642\u0641\u0644"), qFg, qBg, null, new View.OnClickListener() {
            @Override public void onClick(View v) { sendPcQuickAction("/api/pc-remote/power", "{\"mode\":\"lock\"}", t("PC Locked", "\u062a\u0645 \u0642\u0641\u0644 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631")); }
        }), weightLp(1f, 7));
        qRow.addView(makeSmallPcPill("eye_off", t("Privacy", "\u062e\u0635\u0648\u0635\u064a\u0629"), qFg, qBg, null, new View.OnClickListener() {
            @Override public void onClick(View v) { togglePcPrivacyQuick(); }
        }), weightLp(1f, 0));
        hero.addView(qRow);

        // Open PC on Another Laptop (QR Web Client)
        TextView webQrBtn = new TextView(this);
        webQrBtn.setText(t("Open PC on Another Laptop (QR)", "\u0641\u062a\u062d \u0643\u0645\u0628\u064a\u0648\u062a\u0631\u0643 \u0639\u0644\u0649 \u0644\u0627\u0628\u062a\u0648\u0628 (QR)"));
        webQrBtn.setTextColor(pal.accentText);
        webQrBtn.setTextSize(12.5f);
        webQrBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        webQrBtn.setGravity(Gravity.CENTER);
        webQrBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "qr", 15, pal.accentText), null, null, null);
        webQrBtn.setCompoundDrawablePadding(dp(7));
        webQrBtn.setPadding(dp(12), dp(10), dp(12), dp(10));
        webQrBtn.setBackground(TalqaTheme.ripple(TalqaTheme.strokeCard(this, pal.dark ? Color.parseColor("#181A22") : Color.parseColor("#F1F5F9"), pal.line, 13), pal.ripple));
        webQrBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(TalqaHubActivity.this, QrScanActivity.class);
                i.putExtra("qr_mode", "weblogin");
                startActivityForResult(i, REQ_WEB_LOGIN_QR);
            }
        });
        LinearLayout.LayoutParams wqLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wqLp.topMargin = dp(8);
        hero.addView(webQrBtn, wqLp);

        activeWebSessionBanner = new LinearLayout(this);
        activeWebSessionBanner.setOrientation(LinearLayout.HORIZONTAL);
        activeWebSessionBanner.setGravity(Gravity.CENTER_VERTICAL);
        activeWebSessionBanner.setPadding(dp(11), dp(8), dp(9), dp(8));
        activeWebSessionBanner.setBackground(TalqaTheme.strokeCard(this, pal.dark ? Color.parseColor("#241418") : Color.parseColor("#FEF2F2"), Color.parseColor("#44E50914"), 12));
        activeWebSessionBanner.setVisibility((activeWebSessionId != null && !activeWebSessionId.isEmpty()) ? View.VISIBLE : View.GONE);

        TextView sessTxt = new TextView(this);
        sessTxt.setText(t("Laptop web session active", "\u062c\u0644\u0633\u0629 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628 \u0634\u063a\u0627\u0644\u0629 \u0627\u0644\u0622\u0646"));
        sessTxt.setTextColor(Color.parseColor("#E50914"));
        sessTxt.setTextSize(12f);
        sessTxt.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        activeWebSessionBanner.addView(sessTxt, weightLp(1f, 8));

        TextView endSessBtn = new TextView(this);
        endSessBtn.setText(t("End Session", "\u0641\u0635\u0644 \u0627\u0644\u062c\u0644\u0633\u0629"));
        endSessBtn.setTextColor(Color.WHITE);
        endSessBtn.setTextSize(11.5f);
        endSessBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        endSessBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        endSessBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.parseColor("#E50914"), 9), Color.parseColor("#44FFFFFF")));
        endSessBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { revokeActiveWebSessionsAsync(); }
        });
        activeWebSessionBanner.addView(endSessBtn);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = dp(8);
        hero.addView(activeWebSessionBanner, sbLp);

        pcHomeBox.addView(hero, hLp);

        if (cachedPcRoots == null || !cachedPcRoots.ok) {
            SharedPreferences sp = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            boolean hasPcConfig = !sp.getString("pc_host", "").isEmpty() || !sp.getString("remote_url", "").isEmpty();
            LinearLayout offlineBox = new LinearLayout(this);
            offlineBox.setOrientation(LinearLayout.VERTICAL);
            offlineBox.setGravity(Gravity.CENTER);
            offlineBox.setPadding(dp(20), dp(26), dp(20), dp(26));
            offlineBox.setBackground(TalqaTheme.card(this, pal.card, 18));

            TextView msg = new TextView(this);
            msg.setText(hasPcConfig
                    ? t("Connecting to your PC files...\nMake sure TalqaPhone is running on your PC.", "\u062c\u0627\u0631\u064a \u0627\u0644\u0627\u062a\u0635\u0627\u0644 \u0628\u0645\u0644\u0641\u0627\u062a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631...\n\u062a\u0623\u0643\u062f \u0625\u0646 TalqaPhone \u0634\u063a\u0627\u0644 \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631.")
                    : t("No PC paired yet.\nScan the QR code in TalqaPhone on your PC.", "\u0644\u0645 \u064a\u062a\u0645 \u0631\u0628\u0637 \u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0628\u0639\u062f.\n\u0627\u0645\u0633\u062d \u0631\u0645\u0632 QR \u0645\u0646 \u062a\u0637\u0628\u064a\u0642 TalqaPhone \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631."));
            msg.setTextColor(pal.muted);
            msg.setTextSize(12.5f);
            msg.setGravity(Gravity.CENTER);
            offlineBox.addView(msg);

            if (!hasPcConfig) {
                TextView qrBtn = new TextView(this);
                qrBtn.setText(t("Scan QR Code", "\u0645\u0633\u062d \u0631\u0645\u0632 QR"));
                qrBtn.setTextColor(pal.accentInk);
                qrBtn.setTextSize(13.5f);
                qrBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                qrBtn.setGravity(Gravity.CENTER);
                qrBtn.setPadding(dp(20), dp(11), dp(20), dp(11));
                qrBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 99), pal.rippleOnAccent));
                qrBtn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        Intent i = new Intent(TalqaHubActivity.this, MainActivity.class);
                        i.putExtra("open_settings", true);
                        startActivity(i);
                    }
                });
                LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qlp.topMargin = dp(14);
                offlineBox.addView(qrBtn, qlp);
            }
            pcHomeBox.addView(offlineBox);
            return;
        }

        // 2) Quick Folders — Frameless Flat Rows (1:1 Phone Home parity)
        if (!cachedPcRoots.quick.isEmpty()) {
            pcHomeBox.addView(makeAccentSectionTitle(t("Quick Folders", "\u0645\u062c\u0644\u062f\u0627\u062a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0627\u0644\u0633\u0631\u064a\u0639\u0629"), 0));
            for (int i = 0; i < cachedPcRoots.quick.size(); i++) {
                final TalqaHubData.PcQuickFolder qf = cachedPcRoots.quick.get(i);
                String meta = qf.count >= 0 ? String.valueOf(qf.count) : "";
                pcHomeBox.addView(makeIosGroupedRow(qf.icon, pal.accentText, qf.name, meta, new View.OnClickListener() {
                    @Override public void onClick(View v) { openPcDir(qf.path); }
                }));
                if (i < cachedPcRoots.quick.size() - 1) addFlatDivider(pcHomeBox);
            }
        }

        // 3) Drives — Frameless Flat Rows + Calm Storage Bars
        if (!cachedPcRoots.drives.isEmpty()) {
            pcHomeBox.addView(makeAccentSectionTitle(t("Drives", "\u0647\u0627\u0631\u062f\u0627\u062a \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), cachedPcRoots.quick.isEmpty() ? 0 : 16));
            for (int i = 0; i < cachedPcRoots.drives.size(); i++) {
                final TalqaHubData.PcDrive d = cachedPcRoots.drives.get(i);
                LinearLayout dc = new LinearLayout(this);
                dc.setOrientation(LinearLayout.VERTICAL);
                dc.setPadding(dp(6), dp(11), dp(6), dp(11));
                dc.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 12), pal.ripple));
                dc.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openPcDir(d.path); }
                });

                LinearLayout drTop = new LinearLayout(this);
                drTop.setOrientation(LinearLayout.HORIZONTAL);
                drTop.setGravity(Gravity.CENTER_VERTICAL);

                ImageView di = new ImageView(this);
                di.setImageDrawable(TalqaTheme.icon(this, "drive", 21, pal.accentText));
                di.setScaleType(ImageView.ScaleType.CENTER);
                LinearLayout.LayoutParams dilp = new LinearLayout.LayoutParams(dp(28), dp(28));
                dilp.setMarginEnd(dp(14));
                drTop.addView(di, dilp);

                TextView dn = new TextView(this);
                dn.setText(d.name);
                dn.setTextColor(pal.textStrong);
                dn.setTextSize(14.5f);
                dn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                drTop.addView(dn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView df = new TextView(this);
                df.setText(d.total > 0 ? (TalqaHubData.fmtBytes(d.free) + " " + t("free", "\u0645\u062a\u0627\u062d")) : d.path);
                df.setTextColor(pal.textSoft);
                df.setTextSize(12f);
                df.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
                drTop.addView(df);
                dc.addView(drTop);

                if (d.total > 0) {
                    LinearLayout dBar = new LinearLayout(this);
                    dBar.setOrientation(LinearLayout.HORIZONTAL);
                    dBar.setBackground(TalqaTheme.card(this, pal.surface2, 99));
                    if (Build.VERSION.SDK_INT >= 21) dBar.setClipToOutline(true);
                    float usedFrac = Math.max(0.02f, Math.min(0.98f, (float) d.used / (float) d.total));
                    int usedPctD = Math.round(usedFrac * 100f);
                    int barCol = usedPctD >= 93
                            ? Color.parseColor("#FF453A")
                            : (usedPctD >= 86 ? Color.parseColor("#FF9F0A") : Color.parseColor(pal.dark ? "#E4E4E7" : "#27272A"));
                    View usedSeg = new View(this);
                    usedSeg.setBackgroundColor(barCol);
                    dBar.addView(usedSeg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, usedFrac));
                    View freeSeg = new View(this);
                    freeSeg.setBackgroundColor(pal.surface2);
                    dBar.addView(freeSeg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - usedFrac));
                    LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
                    dblp.topMargin = dp(8);
                    dblp.bottomMargin = dp(5);
                    dblp.setMarginStart(dp(42));
                    dc.addView(dBar, dblp);

                    TextView du = new TextView(this);
                    du.setText(TalqaHubData.fmtBytes(d.used) + " / " + TalqaHubData.fmtBytes(d.total));
                    du.setTextColor(pal.muted);
                    du.setTextSize(11f);
                    LinearLayout.LayoutParams dulp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dulp.setMarginStart(dp(42));
                    dc.addView(du, dulp);
                }

                pcHomeBox.addView(dc);
                if (i < cachedPcRoots.drives.size() - 1) addFlatDivider(pcHomeBox);
            }
        }

        // 4) Open Windows — Icons Only Dock
        if (!cachedPcWindows.isEmpty()) {
            pcHomeBox.addView(makeAccentSectionTitle(t("Open Windows", "\u0627\u0644\u0646\u0648\u0627\u0641\u0630 \u0627\u0644\u0645\u0641\u062a\u0648\u062d\u0629"), 16));
            HorizontalScrollView winHsv = new HorizontalScrollView(this);
            winHsv.setHorizontalScrollBarEnabled(false);
            LinearLayout winStrip = new LinearLayout(this);
            winStrip.setOrientation(LinearLayout.HORIZONTAL);
            for (final TalqaHubData.PcWindow w : cachedPcWindows) {
                winStrip.addView(makePcWindowCard(w));
            }
            winHsv.addView(winStrip);
            LinearLayout.LayoutParams whLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            whLp.bottomMargin = dp(10);
            pcHomeBox.addView(winHsv, whLp);
        }
    }

    private void addInsetDivider(LinearLayout parent) {
        addFlatDivider(parent);
    }

    private LinearLayout makeIosGroupedRow(String iconName, int iconColor, String title, String rightMeta, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(11), dp(6), dp(11));
        row.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 12), pal.ripple));

        ImageView iv = new ImageView(this);
        if ("folder".equals(iconName)) {
            iv.setImageDrawable(MacFileArtDrawable.folderList(this, 22, pal.dark));
        } else {
            iv.setImageDrawable(TalqaTheme.icon(this, iconName, 21, iconColor));
        }
        iv.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(28), dp(28));
        ilp.setMarginEnd(dp(14));
        row.addView(iv, ilp);

        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(pal.textStrong);
        t1.setTextSize(14.5f);
        t1.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(t1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightMeta != null && !rightMeta.isEmpty()) {
            TextView rm = new TextView(this);
            rm.setText(rightMeta);
            rm.setTextColor(pal.muted);
            rm.setTextSize(12.5f);
            LinearLayout.LayoutParams rmlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rmlp.setMarginEnd(dp(6));
            row.addView(rm, rmlp);
        }

        ImageView chev = new ImageView(this);
        chev.setImageDrawable(TalqaTheme.icon(this, "chevron_right", 14, pal.muted));
        row.addView(chev, new LinearLayout.LayoutParams(dp(14), dp(14)));

        row.setOnClickListener(l);
        return row;
    }

    private String mapPcProcToIcon(String proc, String title) {
        String s = ((proc != null ? proc : "") + " " + (title != null ? title : "")).toLowerCase(Locale.US);
        if (s.contains("antigravity") || s.contains("code") || s.contains("studio") || s.contains("cmd") || s.contains("powershell") || s.contains("terminal")) return "cpu";
        if (s.contains("chrome") || s.contains("edge") || s.contains("firefox") || s.contains("brave") || s.contains("opera")) return "globe";
        if (s.contains("explorer")) return "folder";
        if (s.contains("whatsapp") || s.contains("telegram") || s.contains("discord")) return "chat";
        if (s.contains("spotify") || s.contains("music")) return "music";
        if (s.contains("vlc") || s.contains("mpv") || s.contains("youtube")) return "video";
        if (s.contains("talqaphone")) return "phone";
        if (s.contains("notepad") || s.contains("word") || s.contains("excel") || s.contains("pdf")) return "doc";
        return "display";
    }

    private String shortPcWindowLabel(TalqaHubData.PcWindow w) {
        String proc = w.proc != null ? w.proc.trim() : "";
        String title = w.title != null ? w.title.trim() : "";
        if ("explorer".equalsIgnoreCase(proc) && !title.isEmpty()) {
            String low = title.toLowerCase(Locale.US);
            String[] suffixes = new String[]{
                    " - file explorer",
                    " - windows explorer",
                    " - \u0645\u0633\u062a\u0643\u0634\u0641 \u0627\u0644\u0645\u0644\u0641\u0627\u062a"
            };
            for (String suf : suffixes) {
                if (low.endsWith(suf) && title.length() > suf.length()) {
                    return title.substring(0, title.length() - suf.length()).trim();
                }
            }
            return title;
        }
        if (!proc.isEmpty()) {
            char c0 = proc.charAt(0);
            if (c0 >= 'a' && c0 <= 'z') {
                return Character.toUpperCase(c0) + proc.substring(1);
            }
            return proc;
        }
        return title;
    }

    private LinearLayout makePcWindowCard(final TalqaHubData.PcWindow w) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(12));
        item.setLayoutParams(lp);

        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 14), pal.ripple));

        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        final String iconKey = ((w.proc != null && !w.proc.isEmpty()) ? w.proc : String.valueOf(w.pid)).toLowerCase(Locale.US);
        iv.setTag(iconKey);
        Bitmap cached = pcWinIconCache.get(iconKey);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
        } else {
            iv.setImageDrawable(TalqaTheme.icon(this, mapPcProcToIcon(w.proc, w.title), 28, w.active ? pal.accentText : pal.textStrong));
            thumbExec.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap bmp = TalqaHubData.fetchPcWindowIcon(TalqaHubActivity.this, w.pid, w.proc);
                    if (bmp != null) {
                        pcWinIconCache.put(iconKey, bmp);
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (iconKey.equals(iv.getTag())) {
                                    iv.setImageBitmap(bmp);
                                }
                            }
                        });
                    }
                }
            });
        }
        iconBox.addView(iv, new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER));
        item.addView(iconBox, new LinearLayout.LayoutParams(dp(48), dp(48)));

        View dot = new View(this);
        dot.setBackground(TalqaTheme.card(this,
                w.active ? pal.accentBg : (pal.dark ? Color.parseColor("#44FFFFFF") : Color.parseColor("#33000000")), 99));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(4), dp(4));
        dlp.topMargin = dp(5);
        item.addView(dot, dlp);

        if (w.active) {
            TextView lbl = new TextView(this);
            lbl.setText(shortPcWindowLabel(w));
            lbl.setTextColor(pal.accentText);
            lbl.setTextSize(11f);
            lbl.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
            lbl.setGravity(Gravity.CENTER);
            lbl.setSingleLine(true);
            lbl.setEllipsize(TextUtils.TruncateAt.END);
            lbl.setMaxWidth(dp(78));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(4);
            item.addView(lbl, llp);
        }

        item.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (TalqaHubData.PcWindow x : cachedPcWindows) x.active = (x == w);
                renderPcHome();
                String pLow = (w.proc != null ? w.proc : "").toLowerCase(Locale.US);
                String tLow = (w.title != null ? w.title : "").toLowerCase(Locale.US);
                if (pLow.contains("antigravity") || tLow.contains("antigravity")) {
                    startActivity(new Intent(TalqaHubActivity.this, AntigravityChatActivity.class));
                    return;
                }
                ioExec.execute(new Runnable() {
                    @Override public void run() {
                        TalqaHubData.pcWindowAction(TalqaHubActivity.this, w.hwnd, "focus");
                    }
                });
                startActivity(new Intent(TalqaHubActivity.this, RemotePcActivity.class));
            }
        });
        item.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                String[] opts = new String[]{
                        t("Focus & View Live", "\u062a\u0631\u0643\u064a\u0632 \u0648\u0639\u0631\u0636 \u0645\u0628\u0627\u0634\u0631"),
                        t("Maximize", "\u062a\u0643\u0628\u064a\u0631"),
                        t("Minimize", "\u062a\u0635\u063a\u064a\u0631"),
                        t("Close Window", "\u0625\u063a\u0644\u0627\u0642 \u0627\u0644\u0646\u0627\u0641\u0630\u0629")
                };
                TalqaTheme.dialog(TalqaHubActivity.this)
                        .setTitle(w.title)
                        .setItems(opts, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, final int which) {
                                final String act = which == 0 ? "focus" : (which == 1 ? "max" : (which == 2 ? "min" : "close"));
                                ioExec.execute(new Runnable() {
                                    @Override public void run() {
                                        TalqaHubData.pcWindowAction(TalqaHubActivity.this, w.hwnd, act);
                                        if (which == 0) {
                                            mainHandler.post(new Runnable() {
                                                @Override public void run() {
                                                    startActivity(new Intent(TalqaHubActivity.this, RemotePcActivity.class));
                                                }
                                            });
                                        } else {
                                            refreshPcRootsAsync();
                                        }
                                    }
                                });
                            }
                        })
                        .show();
                return true;
            }
        });
        return item;
    }

    private List<TalqaHubData.PcAppShortcut> pickPinnedPcApps(List<TalqaHubData.PcAppShortcut> all) {
        List<TalqaHubData.PcAppShortcut> out = new ArrayList<>();
        String[] prefs = new String[]{ "antigravity", "chrome", "explorer", "youtube" };
        for (String p : prefs) {
            if (out.size() >= 3) break;
            for (TalqaHubData.PcAppShortcut a : all) {
                String nm = a.name != null ? a.name.toLowerCase(Locale.US) : "";
                String tg = a.target != null ? a.target.toLowerCase(Locale.US) : "";
                if ((nm.contains(p) || tg.contains(p)) && !out.contains(a)) {
                    out.add(a);
                    break;
                }
            }
        }
        for (TalqaHubData.PcAppShortcut a : all) {
            if (out.size() >= 3) break;
            if (!out.contains(a)) out.add(a);
        }
        return out;
    }

    private void launchPcAppShortcut(final TalqaHubData.PcAppShortcut app) {
        String nLow = app.name != null ? app.name.toLowerCase(Locale.US) : "";
        String tLow = app.target != null ? app.target.toLowerCase(Locale.US) : "";
        if (nLow.contains("antigravity") || tLow.contains("antigravity")) {
            startActivity(new Intent(TalqaHubActivity.this, AntigravityChatActivity.class));
            return;
        }
        if ("explorer".equals(tLow)) {
            if (cachedPcRoots != null && !cachedPcRoots.quick.isEmpty()) {
                openPcDir(cachedPcRoots.quick.get(0).path);
            } else {
                openPcDir("C:\\");
            }
            return;
        }
        Toast.makeText(TalqaHubActivity.this, t("Opening ", "\u062c\u0627\u0631\u064a \u0641\u062a\u062d ") + app.name + "...", Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final boolean ok = TalqaHubData.launchPcApp(TalqaHubActivity.this, app.target);
                if (ok) {
                    try { Thread.sleep(650L); } catch (Exception ignored) {}
                    final List<TalqaHubData.PcWindow> wins = TalqaHubData.fetchPcWindows(TalqaHubActivity.this);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            cachedPcWindows.clear();
                            cachedPcWindows.addAll(wins);
                            if (currentMode == MODE_PC && SEC_HOME.equals(currentSection)) renderPcHome();
                            startActivity(new Intent(TalqaHubActivity.this, RemotePcActivity.class));
                        }
                    });
                }
            }
        });
    }

    private LinearLayout makePcAppTile(final TalqaHubData.PcAppShortcut app) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(2), dp(4), dp(2), dp(4));
        tile.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 14), pal.ripple));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, app.icon, 22, pal.textStrong));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(TalqaTheme.card(this, pal.card, 14));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(48), dp(48));
        ilp.bottomMargin = dp(6);
        tile.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(app.name);
        tv.setTextColor(pal.textSoft);
        tv.setTextSize(11.5f);
        tv.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchPcAppShortcut(app); }
        });
        return tile;
    }

    private LinearLayout makePcAppsFolderTile() {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(2), dp(4), dp(2), dp(4));
        tile.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 14), pal.ripple));

        LinearLayout folderBox = new LinearLayout(this);
        folderBox.setOrientation(LinearLayout.VERTICAL);
        folderBox.setGravity(Gravity.CENTER);
        folderBox.setPadding(dp(5), dp(5), dp(5), dp(5));
        folderBox.setBackground(TalqaTheme.card(this, pal.card, 14));

        String[] miniIcons = new String[]{ "apps", "play_rect", "chat", "doc" };
        int mIdx = 0;
        for (int r = 0; r < 2; r++) {
            LinearLayout mr = new LinearLayout(this);
            mr.setOrientation(LinearLayout.HORIZONTAL);
            mr.setGravity(Gravity.CENTER);
            for (int c = 0; c < 2; c++) {
                ImageView mini = new ImageView(this);
                mini.setImageDrawable(TalqaTheme.icon(this, miniIcons[mIdx++], 9, pal.textStrong));
                mini.setScaleType(ImageView.ScaleType.CENTER);
                mini.setBackground(TalqaTheme.card(this, pal.surface2, 4));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(16), dp(16));
                if (c == 0) mlp.setMarginEnd(dp(3));
                mr.addView(mini, mlp);
            }
            LinearLayout.LayoutParams mrlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r == 0) mrlp.bottomMargin = dp(3);
            folderBox.addView(mr, mrlp);
        }

        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(dp(48), dp(48));
        fblp.bottomMargin = dp(6);
        tile.addView(folderBox, fblp);

        TextView tv = new TextView(this);
        tv.setText(t("All (" + cachedPcApps.size() + ")", "\u0627\u0644\u0643\u0644 (" + cachedPcApps.size() + ")"));
        tv.setTextColor(pal.textSoft);
        tv.setTextSize(11.5f);
        tv.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showIosPcAppsFolder(); }
        });
        return tile;
    }

    private void showIosPcAppsFolder() {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#96000000"));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });

        LinearLayout folder = new LinearLayout(this);
        folder.setOrientation(LinearLayout.VERTICAL);
        folder.setBackground(TalqaTheme.strokeCard(this, pal.dialogBg, pal.line, 28));
        folder.setPadding(dp(16), dp(12), dp(14), dp(16));
        folder.setClickable(true);

        View handle = new View(this);
        handle.setBackground(TalqaTheme.card(this, pal.line, 99));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(10);
        folder.addView(handle, hlp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(2), 0, dp(2), dp(10));

        TextView hTitle = new TextView(this);
        hTitle.setText(t("PC Apps", "\u0628\u0631\u0627\u0645\u062c \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
        hTitle.setTextColor(pal.textStrong);
        hTitle.setTextSize(16.5f);
        hTitle.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        head.addView(hTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView cntPill = new TextView(this);
        cntPill.setText(String.valueOf(cachedPcApps.size()));
        cntPill.setTextColor(pal.textSoft);
        cntPill.setTextSize(11f);
        cntPill.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        cntPill.setPadding(dp(9), dp(3), dp(9), dp(3));
        cntPill.setBackground(TalqaTheme.surfacePill(this, pal, 99));
        LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cplp.setMarginEnd(dp(8));
        head.addView(cntPill, cplp);

        ImageView closeBtn = new ImageView(this);
        closeBtn.setImageDrawable(TalqaTheme.icon(this, "close", 14, pal.textStrong));
        closeBtn.setScaleType(ImageView.ScaleType.CENTER);
        closeBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        closeBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(30)));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        head.addView(closeBtn);
        folder.addView(head);

        // iOS Spotlight Search Bar
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setPadding(dp(11), dp(6), dp(11), dp(6));
        searchBar.setBackground(TalqaTheme.surfacePill(this, pal, 14));

        ImageView sIc = new ImageView(this);
        sIc.setImageDrawable(TalqaTheme.icon(this, "search", 14, pal.muted));
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(dp(14), dp(14));
        silp.setMarginEnd(dp(8));
        searchBar.addView(sIc, silp);

        EditText searchEd = new EditText(this);
        searchEd.setHint(t("Search apps...", "\u0627\u0628\u062d\u062b \u0639\u0646 \u0628\u0631\u0646\u0627\u0645\u062c..."));
        searchEd.setHintTextColor(pal.muted);
        searchEd.setTextColor(pal.textStrong);
        searchEd.setTextSize(13.5f);
        searchEd.setSingleLine(true);
        searchEd.setBackgroundColor(Color.TRANSPARENT);
        searchEd.setPadding(0, dp(3), 0, dp(3));
        searchBar.addView(searchEd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.bottomMargin = dp(12);
        folder.addView(searchBar, sblp);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        sv.setScrollbarFadingEnabled(false);
        if (Build.VERSION.SDK_INT >= 16) sv.setScrollBarSize(dp(3));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable thumb = makeCard(pal.dark ? "#55FFFFFF" : "#330F172A", 99);
            thumb.setSize(dp(3), dp(36));
            sv.setVerticalScrollbarThumbDrawable(thumb);
        }

        final LinearLayout gridBox = new LinearLayout(this);
        gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setPadding(0, 0, dp(6), 0);
        sv.addView(gridBox);

        final Runnable[] renderGrid = new Runnable[1];
        final String[] queryHolder = new String[]{ "" };
        renderGrid[0] = new Runnable() {
            @Override public void run() {
                gridBox.removeAllViews();
                String q = queryHolder[0].toLowerCase(Locale.US).trim();
                List<TalqaHubData.PcAppShortcut> filtered = new ArrayList<>();
                for (TalqaHubData.PcAppShortcut a : cachedPcApps) {
                    if (q.isEmpty() || (a.name != null && a.name.toLowerCase(Locale.US).contains(q))) {
                        filtered.add(a);
                    }
                }
                if (filtered.isEmpty()) {
                    TextView empty = new TextView(TalqaHubActivity.this);
                    empty.setText(t("No matching apps", "\u0644\u0627 \u062a\u0648\u062c\u062f \u0628\u0631\u0627\u0645\u062c \u0645\u0637\u0627\u0628\u0642\u0629"));
                    empty.setTextColor(pal.muted);
                    empty.setTextSize(13f);
                    empty.setGravity(Gravity.CENTER);
                    empty.setPadding(0, dp(24), 0, dp(24));
                    gridBox.addView(empty);
                    return;
                }
                for (int i = 0; i < filtered.size(); i += 4) {
                    LinearLayout row = new LinearLayout(TalqaHubActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    for (int c = 0; c < 4; c++) {
                        int idx = i + c;
                        LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        if (c < 3) cellLp.setMarginEnd(dp(8));
                        if (idx < filtered.size()) {
                            final TalqaHubData.PcAppShortcut app = filtered.get(idx);
                            LinearLayout tile = makePcAppTile(app);
                            tile.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) {
                                    dlg.dismiss();
                                    launchPcAppShortcut(app);
                                }
                            });
                            row.addView(tile, cellLp);
                        } else {
                            row.addView(new View(TalqaHubActivity.this), cellLp);
                        }
                    }
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(9);
                    gridBox.addView(row, rlp);
                }
            }
        };
        renderGrid[0].run();

        searchEd.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                queryHolder[0] = s != null ? s.toString() : "";
                renderGrid[0].run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int folderW = Math.min(dp(352), Math.round(screenW * 0.88f));
        int maxH = Math.round(screenH * 0.52f);
        folder.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(folderW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        scrim.addView(folder, flp);

        AnimationSet zoomIn = new AnimationSet(true);
        zoomIn.setInterpolator(new DecelerateInterpolator());
        zoomIn.setDuration(210);
        zoomIn.addAnimation(new ScaleAnimation(0.90f, 1.0f, 0.90f, 1.0f,
                Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f));
        zoomIn.addAnimation(new AlphaAnimation(0f, 1f));
        folder.startAnimation(zoomIn);

        dlg.setContentView(scrim);
        dlg.show();
    }

    private LinearLayout.LayoutParams weightLp(float w, int endDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.setMarginEnd(dp(endDp));
        return lp;
    }

    private TextView makeSmallPcPill(String icon, String label, String fgHex, String bgHex, String strokeHex, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(fgHex));
        tv.setTextSize(12f);
        tv.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
        tv.setGravity(Gravity.CENTER);
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(sfIcon(icon, 14, fgHex), null, null, null);
        tv.setCompoundDrawablePadding(dp(5));
        tv.setPadding(dp(8), dp(9), dp(8), dp(9));
        tv.setBackground(TalqaTheme.ripple(makeCard(bgHex, 12), pal.ripple));
        tv.setOnClickListener(l);
        return tv;
    }

    private void wakePcQuick() {
        Toast.makeText(this, t("Sending Wake signal...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 \u0625\u0634\u0627\u0631\u0629 \u0625\u064a\u0642\u0627\u0638..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                SharedPreferences p = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                RemotePcActivity.sendWakeOnLanPacket(p.getString("pc_mac", ""), p.getString("pc_host", ""));
                final boolean ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-remote/power", "{\"mode\":\"wake_screen\"}");
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(TalqaHubActivity.this,
                                ok ? t("PC is awake ✓", "\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0635\u0627\u062d\u064a \u2713") : t("Wake-on-LAN packet sent", "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 \u0625\u0634\u0627\u0631\u0629 Wake-on-LAN"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void togglePcPrivacyQuick() {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final org.json.JSONObject resp = TalqaHubData.pcPostJsonObj(TalqaHubActivity.this, "/api/pc-remote/privacy", "{\"toggle\":true}");
                final boolean ok = resp != null && resp.optBoolean("ok", false);
                final boolean enabled = resp != null && resp.optBoolean("enabled", false);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        String msg = !ok
                                ? t("PC unreachable", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0648\u0635\u0648\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631")
                                : (enabled
                                    ? t("PC Screen Blacked Out (Esc x3 to exit)", "\u062a\u0645 \u0625\u062e\u0641\u0627\u0621 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 (Esc 3 \u0645\u0631\u0627\u062a \u0644\u0644\u0625\u0644\u063a\u0627\u0621)")
                                    : t("PC Screen Restored", "\u062a\u0645 \u0625\u0638\u0647\u0627\u0631 \u0634\u0627\u0634\u0629 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
                        Toast.makeText(TalqaHubActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void sendPcQuickAction(final String endpoint, final String body, final String okMsg) {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final boolean ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, endpoint, body);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(TalqaHubActivity.this, ok ? okMsg : t("PC unreachable", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0648\u0635\u0648\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    // ==================== UNIFIED EXPLORER VIEW (PHONE SECTIONS + PC BROWSER) ====================

    private LinearLayout buildExplorerView() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // Explorer Toolbar Row
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(8));

        ImageView back = new ImageView(this);
        back.setImageDrawable(TalqaTheme.icon(this, "back", 18, pal.textStrong));
        back.setScaleType(ImageView.ScaleType.CENTER);
        back.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.card, 99), pal.ripple));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        backLp.setMarginEnd(dp(10));
        bar.addView(back, backLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        expTitle = new TextView(this);
        expTitle.setTextColor(pal.textStrong);
        expTitle.setTextSize(15f);
        expTitle.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        expTitle.setSingleLine(true);
        expTitle.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(expTitle);

        expPathSub = new TextView(this);
        expPathSub.setTextColor(pal.muted);
        expPathSub.setTextSize(11f);
        expPathSub.setSingleLine(true);
        expPathSub.setEllipsize(TextUtils.TruncateAt.START);
        titleCol.addView(expPathSub);
        bar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        expUploadBtn = new ImageView(this);
        expUploadBtn.setImageDrawable(TalqaTheme.icon(this, "upload", 16, pal.textStrong));
        expUploadBtn.setScaleType(ImageView.ScaleType.CENTER);
        expUploadBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.surface2, 99), pal.ripple));
        expUploadBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFileToUploadToPc(); }
        });
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(34), dp(34));
        ulp.setMarginEnd(dp(6));
        expUploadBtn.setVisibility(View.GONE);
        bar.addView(expUploadBtn, ulp);

        expAddBtn = new ImageView(this);
        expAddBtn.setImageDrawable(TalqaTheme.icon(this, "plus", 16, pal.text));
        expAddBtn.setScaleType(ImageView.ScaleType.CENTER);
        expAddBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        expAddBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { promptNewFolder(); }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(dp(34), dp(34));
        alp.setMarginEnd(dp(6));
        expAddBtn.setVisibility(View.GONE);
        bar.addView(expAddBtn, alp);

        expSortBtn = new ImageView(this);
        expSortBtn.setImageDrawable(TalqaTheme.icon(this, "sort", 16, pal.text));
        expSortBtn.setScaleType(ImageView.ScaleType.CENTER);
        expSortBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        expSortBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showSortPopover(expSortBtn); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(34), dp(34));
        slp.setMarginEnd(dp(6));
        bar.addView(expSortBtn, slp);

        expViewBtn = new ImageView(this);
        expViewBtn.setImageDrawable(TalqaTheme.icon(this, "grid", 16, pal.text));
        expViewBtn.setScaleType(ImageView.ScaleType.CENTER);
        expViewBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        expViewBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showViewModePopover(expViewBtn); }
        });
        bar.addView(expViewBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));
        wrap.addView(bar);

        // Clickable Breadcrumb Trail (PC 1:1 parity)
        expCrumbScroll = new HorizontalScrollView(this);
        expCrumbScroll.setHorizontalScrollBarEnabled(false);
        expCrumbScroll.setVisibility(View.GONE);
        expCrumbRow = new LinearLayout(this);
        expCrumbRow.setOrientation(LinearLayout.HORIZONTAL);
        expCrumbRow.setGravity(Gravity.CENTER_VERTICAL);
        expCrumbRow.setPadding(dp(12), 0, dp(12), dp(8));
        expCrumbScroll.addView(expCrumbRow);
        wrap.addView(expCrumbScroll);

        // Sleek iOS Search Bar
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(12), dp(2), dp(10), dp(2));
        searchWrap.setBackground(TalqaTheme.surfacePill(this, pal, 14));
        ImageView sIco = new ImageView(this);
        sIco.setImageDrawable(TalqaTheme.icon(this, "search", 15, pal.muted));
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(dp(15), dp(15));
        silp.setMarginEnd(dp(8));
        searchWrap.addView(sIco, silp);

        expSearchInput = new EditText(this);
        expSearchInput.setHint(t("Search files...", "\u0627\u0628\u062d\u062b \u0641\u064a \u0627\u0644\u0645\u0644\u0641\u0627\u062a..."));
        expSearchInput.setHintTextColor(pal.muted);
        expSearchInput.setTextColor(pal.textStrong);
        expSearchInput.setTextSize(13f);
        expSearchInput.setSingleLine(true);
        expSearchInput.setBackgroundColor(Color.TRANSPARENT);
        expSearchInput.setPadding(0, dp(8), 0, dp(8));
        expSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                applyFilterAndSort();
            }
        });
        searchWrap.addView(expSearchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.setMargins(dp(12), 0, dp(12), dp(8));
        wrap.addView(searchWrap, swLp);

        // Storage Cleaner Storage Breakdown Card (1:1 PC Cleaner Bar)
        expCleanerHeaderCard = new LinearLayout(this);
        expCleanerHeaderCard.setOrientation(LinearLayout.VERTICAL);
        expCleanerHeaderCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        expCleanerHeaderCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        expCleanerHeaderCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams chcLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chcLp.setMargins(dp(12), 0, dp(12), dp(8));
        wrap.addView(expCleanerHeaderCard, chcLp);

        // Sub-Filter Pills Row (Gallery / Documents / Apps / Cleaner)
        expSubFilterScroll = new HorizontalScrollView(this);
        expSubFilterScroll.setHorizontalScrollBarEnabled(false);
        expSubFilterScroll.setVisibility(View.GONE);
        expSubFilterRow = new LinearLayout(this);
        expSubFilterRow.setOrientation(LinearLayout.HORIZONTAL);
        expSubFilterRow.setPadding(dp(12), 0, dp(12), dp(8));
        expSubFilterScroll.addView(expSubFilterRow);
        wrap.addView(expSubFilterScroll);

        // Clipboard Paste Bar (Copy / Cut -> Paste Here)
        expPasteBar = new LinearLayout(this);
        expPasteBar.setOrientation(LinearLayout.HORIZONTAL);
        expPasteBar.setGravity(Gravity.CENTER_VERTICAL);
        expPasteBar.setVisibility(View.GONE);

        expPasteBtn = new TextView(this);
        expPasteBtn.setTextColor(pal.textStrong);
        expPasteBtn.setTextSize(12.5f);
        expPasteBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        expPasteBtn.setGravity(Gravity.CENTER);
        expPasteBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        expPasteBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 99), pal.ripple));
        expPasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pasteClipboardHere(); }
        });
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pblp.setMarginEnd(dp(8));
        expPasteBar.addView(expPasteBtn, pblp);

        ImageView pasteCancelBtn = new ImageView(this);
        pasteCancelBtn.setImageDrawable(TalqaTheme.icon(this, "close", 14, pal.muted));
        pasteCancelBtn.setScaleType(ImageView.ScaleType.CENTER);
        pasteCancelBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
        pasteCancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                clipPaths.clear();
                clipMode = "";
                syncPasteBarUi();
            }
        });
        expPasteBar.addView(pasteCancelBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));

        LinearLayout.LayoutParams pbWrapLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbWrapLp.setMargins(dp(12), 0, dp(12), dp(8));
        wrap.addView(expPasteBar, pbWrapLp);

        // Storage Cleaner Summary Banner
        expCleanerBanner = new LinearLayout(this);
        expCleanerBanner.setOrientation(LinearLayout.HORIZONTAL);
        expCleanerBanner.setGravity(Gravity.CENTER_VERTICAL);
        expCleanerBanner.setPadding(dp(14), dp(11), dp(12), dp(11));
        expCleanerBanner.setBackground(TalqaTheme.card(this, pal.accentSoft, 16));
        expCleanerBanner.setVisibility(View.GONE);
        expCleanerSummary = new TextView(this);
        expCleanerSummary.setTextColor(pal.textStrong);
        expCleanerSummary.setTextSize(12.5f);
        expCleanerSummary.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        expCleanerBanner.addView(expCleanerSummary, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        expCleanerActionBtn = new TextView(this);
        expCleanerActionBtn.setText(t("Clean All", "\u062d\u0630\u0641 \u0627\u0644\u0645\u0643\u0631\u0631"));
        expCleanerActionBtn.setTextColor(pal.accentInk);
        expCleanerActionBtn.setTextSize(11.5f);
        expCleanerActionBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        expCleanerActionBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        expCleanerActionBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 99), pal.rippleOnAccent));
        expCleanerActionBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmCleanDuplicates(); }
        });
        expCleanerBanner.addView(expCleanerActionBtn);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.setMargins(dp(12), 0, dp(12), dp(8));
        wrap.addView(expCleanerBanner, cbLp);

        // Content List / Grid Stack wrapped in Pull-to-Refresh
        FrameLayout listStack = new FrameLayout(this);
        itemAdapter = new FileItemAdapter();

        expListView = new DragSelectListView(this);
        expListView.setDivider(null);
        expListView.setDividerHeight(0);
        expListView.setSelector(android.R.color.transparent);
        expListView.setCacheColorHint(Color.TRANSPARENT);
        expListView.setPadding(dp(10), dp(4), dp(10), dp(24));
        expListView.setClipToPadding(false);
        expListView.setAdapter(itemAdapter);
        listStack.addView(expListView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        expAlbumsScroll = new ScrollView(this);
        expAlbumsScroll.setVisibility(View.GONE);
        expAlbumsScroll.setVerticalScrollBarEnabled(false);
        expAlbumsContainer = new LinearLayout(this);
        expAlbumsContainer.setOrientation(LinearLayout.VERTICAL);
        expAlbumsContainer.setPadding(dp(12), dp(4), dp(12), dp(28));
        expAlbumsScroll.addView(expAlbumsContainer, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        listStack.addView(expAlbumsScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        expEmptyTxt = new TextView(this);
        expEmptyTxt.setTextColor(pal.muted);
        expEmptyTxt.setTextSize(13f);
        expEmptyTxt.setGravity(Gravity.CENTER);
        expEmptyTxt.setVisibility(View.GONE);
        listStack.addView(expEmptyTxt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Floating Bottom Selection Action Dock (1:1 PC #selDock parity, enlarged touch targets)
        expSelDock = new HorizontalScrollView(this);
        expSelDock.setHorizontalScrollBarEnabled(false);
        expSelDock.setBackground(TalqaTheme.strokeCard(this,
                pal.dark ? Color.parseColor("#F515161E") : pal.dialogBg, pal.line, 99));
        if (Build.VERSION.SDK_INT >= 21) expSelDock.setElevation(dp(16));
        expSelDock.setClickable(true);
        expSelDock.setVisibility(View.GONE);

        LinearLayout selDockRow = new LinearLayout(this);
        selDockRow.setOrientation(LinearLayout.HORIZONTAL);
        selDockRow.setGravity(Gravity.CENTER_VERTICAL);
        selDockRow.setPadding(dp(12), dp(9), dp(12), dp(9));
        expSelDock.addView(selDockRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        expSelCount = new TextView(this);
        expSelCount.setText("0");
        expSelCount.setTextColor(pal.textStrong);
        expSelCount.setTextSize(15.5f);
        expSelCount.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        expSelCount.setGravity(Gravity.CENTER);
        expSelCount.setMinWidth(dp(28));
        expSelCount.setPadding(dp(6), 0, dp(8), 0);
        selDockRow.addView(expSelCount);

        View sep1 = new View(this);
        sep1.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams s1lp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(24));
        s1lp.setMargins(dp(4), 0, dp(4), 0);
        selDockRow.addView(sep1, s1lp);

        selBtnCopy = makeDockActionBtn("copy", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { copySelectedItems(); }
        });
        selDockRow.addView(selBtnCopy);

        selBtnCut = makeDockActionBtn("cut", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { cutSelectedItems(); }
        });
        selDockRow.addView(selBtnCut);

        selBtnTransfer = makeDockActionBtn("upload", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { transferSelectedItems(); }
        });
        selDockRow.addView(selBtnTransfer);

        selBtnShare = makeDockActionBtn("share", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { shareSelectedItems(); }
        });
        selDockRow.addView(selBtnShare);

        selBtnDelete = makeDockActionBtn("trash", pal.danger, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteSelectedItems(); }
        });
        selDockRow.addView(selBtnDelete);

        selBtnMore = makeDockActionBtn("dots", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) {
                List<TalqaHubData.FileItem> sel = getSelectedItems();
                if (sel.size() == 1) showPcActionSheet(sel.get(0));
            }
        });
        selDockRow.addView(selBtnMore);

        View sep2 = new View(this);
        sep2.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams s2lp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(24));
        s2lp.setMargins(dp(4), 0, dp(4), 0);
        selDockRow.addView(sep2, s2lp);

        selBtnAll = makeDockActionBtn("select_all", pal.textStrong, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleSelectAll(); }
        });
        selDockRow.addView(selBtnAll);

        ImageView selBtnClose = makeDockActionBtn("close", pal.muted, new View.OnClickListener() {
            @Override public void onClick(View v) { exitSelectionMode(); }
        });
        selDockRow.addView(selBtnClose);

        FrameLayout.LayoutParams sdLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sdLp.bottomMargin = dp(18);
        sdLp.leftMargin = dp(10);
        sdLp.rightMargin = dp(10);
        listStack.addView(expSelDock, sdLp);

        expPullRefresh = new PullToRefreshLayout(this, pal);
        expPullRefresh.addContentAndOverlay(listStack);
        expPullRefresh.setScrollTarget(expListView);
        expPullRefresh.setOnRefreshListener(new Runnable() {
            @Override public void run() { refreshCurrentExplorer(); }
        });
        wrap.addView(expPullRefresh, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return wrap;
    }

    private void refreshCurrentExplorer() {
        lastGithubCheckAt = 0L;
        dismissedUpdCode = -1;
        checkPcUpdateInHubAsync();
        if (SEC_GALLERY.equals(currentSection)) {
            if (activeGalleryAlbum == null) {
                loadGalleryAlbumsAsync();
            } else if ("__all_media__".equals(activeGalleryAlbum.path) || "__all_videos__".equals(activeGalleryAlbum.path)) {
                loadGalleryAsync();
            } else {
                openGalleryFolderAlbumAsync(new File(activeGalleryAlbum.path));
            }
        } else if (SEC_DOWNLOADS.equals(currentSection) || SEC_FILES.equals(currentSection)) {
            if (currentLocalDir != null) openLocalDir(currentLocalDir);
            else if (expPullRefresh != null) expPullRefresh.finishRefreshing();
        } else if (SEC_DOCS.equals(currentSection)) {
            loadDocsAsync();
        } else if (SEC_APPS.equals(currentSection)) {
            loadAppsAsync();
        } else if (SEC_CLEANER.equals(currentSection)) {
            loadCleanerAsync();
        } else if (SEC_PC_FILES.equals(currentSection)) {
            if (currentPcDir != null && !currentPcDir.isEmpty()) openPcDir(currentPcDir);
            else if (expPullRefresh != null) expPullRefresh.finishRefreshing();
        } else if (expPullRefresh != null) {
            expPullRefresh.finishRefreshing();
        }
    }

    private void renderBreadcrumbs(String fullPath, final boolean isPc) {
        if (expCrumbScroll == null || expCrumbRow == null) return;
        expCrumbRow.removeAllViews();
        if (fullPath == null || fullPath.trim().isEmpty()) {
            expCrumbScroll.setVisibility(View.GONE);
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<String> targets = new ArrayList<>();
        if (isPc) {
            String p = fullPath.trim();
            while (p.length() > 3 && (p.endsWith("\\") || p.endsWith("/"))) p = p.substring(0, p.length() - 1);
            if (p.length() >= 2 && p.charAt(1) == ':') {
                String drive = p.substring(0, 2) + "\\";
                labels.add(p.substring(0, 2));
                targets.add(drive);
                String rest = p.length() > 3 ? p.substring(3) : "";
                if (!rest.isEmpty()) {
                    String[] parts = rest.split("[\\\\/]+");
                    StringBuilder cur = new StringBuilder(drive);
                    for (String seg : parts) {
                        if (seg == null || seg.isEmpty()) continue;
                        if (cur.charAt(cur.length() - 1) != '\\') cur.append('\\');
                        cur.append(seg);
                        labels.add(seg);
                        targets.add(cur.toString());
                    }
                }
            } else {
                labels.add(p);
                targets.add(p);
            }
        } else {
            String rootPath = Environment.getExternalStorageDirectory().getAbsolutePath();
            String normRoot = normPrefPath(rootPath);
            String normFull = normPrefPath(fullPath);
            labels.add(t("Phone", "\u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644"));
            targets.add(rootPath);
            String rel = "";
            if (normFull.startsWith(normRoot)) {
                rel = normFull.substring(normRoot.length());
            } else if (normFull.startsWith("/sdcard")) {
                rel = normFull.substring("/sdcard".length());
            }
            if (rel.startsWith("/")) rel = rel.substring(1);
            if (!rel.isEmpty()) {
                String[] parts = rel.split("/+");
                StringBuilder cur = new StringBuilder(rootPath);
                for (String seg : parts) {
                    if (seg == null || seg.isEmpty()) continue;
                    if (cur.charAt(cur.length() - 1) != '/') cur.append('/');
                    cur.append(seg);
                    labels.add(seg);
                    targets.add(cur.toString());
                }
            }
        }
        if (labels.isEmpty()) {
            expCrumbScroll.setVisibility(View.GONE);
            return;
        }
        expCrumbScroll.setVisibility(View.VISIBLE);
        for (int i = 0; i < labels.size(); i++) {
            final boolean isLast = (i == labels.size() - 1);
            final String targetPath = targets.get(i);
            TextView chip = new TextView(this);
            chip.setText(labels.get(i));
            chip.setTextSize(11.5f);
            chip.setTypeface(Typeface.create("sans-serif-medium", isLast ? Typeface.BOLD : Typeface.NORMAL));
            chip.setTextColor(isLast ? pal.textStrong : pal.textSoft);
            chip.setPadding(dp(10), dp(4), dp(10), dp(4));
            chip.setBackground(isLast
                    ? TalqaTheme.calmActivePill(this, pal, 99)
                    : TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
            if (!isLast) {
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (isPc) openPcDir(targetPath);
                        else openLocalDir(new File(targetPath));
                    }
                });
            }
            expCrumbRow.addView(chip);
            if (!isLast) {
                ImageView sep = new ImageView(this);
                sep.setImageDrawable(TalqaTheme.icon(this, "chevron_right", 12, pal.muted));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(12), dp(12));
                slp.setMarginStart(dp(4));
                slp.setMarginEnd(dp(4));
                expCrumbRow.addView(sep, slp);
            }
        }
        expCrumbScroll.post(new Runnable() {
            @Override public void run() {
                if (expCrumbScroll != null) {
                    expCrumbScroll.fullScroll(isAr() ? HorizontalScrollView.FOCUS_LEFT : HorizontalScrollView.FOCUS_RIGHT);
                }
            }
        });
    }

    private void syncFolderMediaFilterPills() {
        if (!SEC_DOWNLOADS.equals(currentSection) && !SEC_FILES.equals(currentSection) && !SEC_PC_FILES.equals(currentSection)) {
            return;
        }
        int pCnt = 0, vCnt = 0;
        for (TalqaHubData.FileItem it : rawItems) {
            if (it.isDir) continue;
            if (it.isImage) pCnt++;
            else if (it.isVideo) vCnt++;
        }
        if (pCnt == 0 && vCnt == 0) {
            subFilter = "all";
            expSubFilterScroll.setVisibility(View.GONE);
            return;
        }
        List<String[]> tabs = new ArrayList<>();
        tabs.add(new String[]{"all", t("All", "\u0627\u0644\u0643\u0644")});
        if (pCnt > 0) tabs.add(new String[]{"photos", t("Photos", "\u0627\u0644\u0635\u0648\u0631") + " (" + pCnt + ")"});
        if (vCnt > 0) tabs.add(new String[]{"videos", t("Videos", "\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a") + " (" + vCnt + ")"});
        if ("photos".equals(subFilter) && pCnt == 0) subFilter = "all";
        if ("videos".equals(subFilter) && vCnt == 0) subFilter = "all";
        setSubFilters(tabs.toArray(new String[0][]), subFilter);
    }

    private String normPrefPath(String p) {
        if (p == null) return "";
        String k = p.trim();
        if (k.startsWith("/storage/emulated/0")) {
            k = "/sdcard" + k.substring("/storage/emulated/0".length());
        }
        while (k.length() > 1 && (k.endsWith("/") || k.endsWith("\\"))) {
            if (k.length() == 3 && k.charAt(1) == ':') break;
            k = k.substring(0, k.length() - 1);
        }
        return k;
    }

    private String currentViewPrefKey() {
        if (SEC_GALLERY.equals(currentSection)) {
            return activeGalleryAlbum == null
                    ? "sec:gallery_albums"
                    : ("album:" + normPrefPath(activeGalleryAlbum.path));
        }
        if (SEC_DOWNLOADS.equals(currentSection) || SEC_FILES.equals(currentSection)) {
            return "local:" + (currentLocalDir != null ? normPrefPath(currentLocalDir.getAbsolutePath()) : currentSection);
        }
        if (SEC_PC_FILES.equals(currentSection)) {
            return "pc:" + normPrefPath(currentPcDir).toLowerCase(Locale.US);
        }
        return "sec:" + currentSection;
    }

    private void restoreLocationPrefs(int defaultView, int defaultSort) {
        SharedPreferences sp = getSharedPreferences("talqa_view_prefs", MODE_PRIVATE);
        String key = currentViewPrefKey();
        int vm = sp.getInt("vm:" + key, -1);
        if (vm >= VIEW_LIST && vm <= VIEW_LARGE) {
            viewMode = vm;
        } else if (sp.contains("v:" + key)) {
            viewMode = sp.getBoolean("v:" + key, defaultView != VIEW_LIST) ? VIEW_GRID : VIEW_LIST;
        } else {
            viewMode = defaultView;
        }
        sortMode = sp.getInt("s:" + key, defaultSort);
    }

    private void saveCurrentViewMode() {
        getSharedPreferences("talqa_view_prefs", MODE_PRIVATE)
                .edit().putInt("vm:" + currentViewPrefKey(), viewMode).apply();
    }

    private void saveCurrentSortMode() {
        getSharedPreferences("talqa_view_prefs", MODE_PRIVATE)
                .edit().putInt("s:" + currentViewPrefKey(), sortMode).apply();
    }

    private boolean isShowingGalleryAlbums() {
        return SEC_GALLERY.equals(currentSection) && activeGalleryAlbum == null;
    }

    private void applyViewMode() {
        String icoName = "grid";
        if (viewMode == VIEW_LIST) icoName = "list";
        else if (viewMode == VIEW_COMPACT) icoName = "grid_compact";
        else if (viewMode == VIEW_LARGE) icoName = "grid_large";
        expViewBtn.setImageDrawable(TalqaTheme.icon(this, icoName, 16, pal.textStrong));
        if (isShowingGalleryAlbums()) {
            expListView.setVisibility(View.GONE);
            if (expAlbumsScroll != null) expAlbumsScroll.setVisibility(View.VISIBLE);
            if (expPullRefresh != null) expPullRefresh.setScrollTarget(expAlbumsScroll);
            syncPasteBarUi();
            renderGalleryAlbums();
            return;
        }
        if (expAlbumsScroll != null) expAlbumsScroll.setVisibility(View.GONE);
        expListView.setVisibility(View.VISIBLE);
        if (expPullRefresh != null) expPullRefresh.setScrollTarget(expListView);
        syncSelectionUi();
        syncPasteBarUi();
        rebuildDisplayRows();
        itemAdapter.notifyDataSetChanged();
    }

    private ImageView makeDockActionBtn(String icon, int color, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, icon, 22, color));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 99), pal.ripple));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(46)));
        iv.setOnClickListener(l);
        return iv;
    }

    private void applyDragRangeTo(int targetIdx) {
        if (dragAnchorIdx < 0 || targetIdx < 0 || targetIdx >= dragVisualOrder.size()) return;
        dragLastIdx = targetIdx;
        int lo = Math.min(dragAnchorIdx, targetIdx);
        int hi = Math.max(dragAnchorIdx, targetIdx);
        selectedPaths.clear();
        selectedPaths.addAll(dragPreSelected);
        for (int k = lo; k <= hi; k++) {
            String p = dragVisualOrder.get(k);
            if (dragAddMode) selectedPaths.add(p);
            else selectedPaths.remove(p);
        }
        selectionMode = true;
        syncSelectionUi();
        if (itemAdapter != null) itemAdapter.notifyDataSetChanged();
    }

    private void startDragSelect(TalqaHubData.FileItem startItem) {
        if (startItem == null || startItem.path == null) return;
        dragVisualOrder.clear();
        for (DisplayRow dr : displayRows) {
            if (dr.type == DisplayRow.TYPE_LIST && dr.single != null && dr.single.path != null) {
                dragVisualOrder.add(dr.single.path);
            } else if (dr.type == DisplayRow.TYPE_GRID && dr.rowItems != null) {
                for (TalqaHubData.FileItem gi : dr.rowItems) {
                    if (gi != null && gi.path != null) dragVisualOrder.add(gi.path);
                }
            }
        }
        int idx = dragVisualOrder.indexOf(startItem.path);
        if (idx < 0) return;
        dragPreSelected.clear();
        dragPreSelected.addAll(selectedPaths);
        dragAddMode = !dragPreSelected.contains(startItem.path);
        dragAnchorIdx = idx;
        dragLastIdx = -1;
        dragSelecting = true;
        applyDragRangeTo(idx);
        if (expPullRefresh != null) expPullRefresh.requestDisallowInterceptTouchEvent(true);
        if (expListView != null) expListView.onExternalDragStarted();
    }

    private void toggleSelectItem(TalqaHubData.FileItem it) {
        if (it == null || it.path == null) return;
        selectionMode = true;
        if (selectedPaths.contains(it.path)) selectedPaths.remove(it.path);
        else selectedPaths.add(it.path);
        if (selectedPaths.isEmpty()) selectionMode = false;
        syncSelectionUi();
        itemAdapter.notifyDataSetChanged();
    }

    private void exitSelectionMode() {
        boolean had = selectionMode || !selectedPaths.isEmpty();
        selectionMode = false;
        selectedPaths.clear();
        if (had) {
            syncSelectionUi();
            if (itemAdapter != null) itemAdapter.notifyDataSetChanged();
        }
    }

    private void toggleSelectAll() {
        if (shownItems.isEmpty()) return;
        if (selectedPaths.size() >= shownItems.size()) {
            selectedPaths.clear();
            selectionMode = false;
        } else {
            selectionMode = true;
            selectedPaths.clear();
            for (TalqaHubData.FileItem it : shownItems) {
                if (it != null && it.path != null) selectedPaths.add(it.path);
            }
        }
        syncSelectionUi();
        itemAdapter.notifyDataSetChanged();
    }

    private List<TalqaHubData.FileItem> getSelectedItems() {
        List<TalqaHubData.FileItem> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (TalqaHubData.FileItem it : shownItems) {
            if (it != null && selectedPaths.contains(it.path) && seen.add(it.path)) out.add(it);
        }
        for (TalqaHubData.FileItem it : rawItems) {
            if (it != null && selectedPaths.contains(it.path) && seen.add(it.path)) out.add(it);
        }
        return out;
    }

    private void syncSelectionUi() {
        int cnt = selectedPaths.size();
        if (expPullRefresh != null) {
            expPullRefresh.setPullEnabled(!selectionMode);
        }
        if (expListView != null) {
            expListView.setPadding(dp(10), dp(4), dp(10), cnt > 0 ? dp(100) : dp(24));
        }
        if (expSelDock == null) return;
        if (cnt <= 0) {
            expSelDock.setVisibility(View.GONE);
            return;
        }
        boolean wasHidden = expSelDock.getVisibility() != View.VISIBLE;
        expSelDock.setVisibility(View.VISIBLE);
        if (wasHidden) {
            expSelDock.setAlpha(0f);
            expSelDock.setTranslationY(dp(18));
            expSelDock.animate().alpha(1f).translationY(0f).setDuration(160).start();
        }
        expSelCount.setText(String.valueOf(cnt));
        boolean isPcSec = SEC_PC_FILES.equals(currentSection);
        boolean isAppsSec = SEC_APPS.equals(currentSection);
        boolean hasFile = false;
        for (TalqaHubData.FileItem it : getSelectedItems()) {
            if (!it.isDir) { hasFile = true; break; }
        }
        selBtnCopy.setVisibility((!isPcSec && !isAppsSec) ? View.VISIBLE : View.GONE);
        selBtnCut.setVisibility((!isPcSec && !isAppsSec) ? View.VISIBLE : View.GONE);
        selBtnTransfer.setImageDrawable(TalqaTheme.icon(this, isPcSec ? "download" : "upload", 22, pal.textStrong));
        selBtnTransfer.setVisibility(hasFile ? View.VISIBLE : View.GONE);
        selBtnShare.setVisibility((!isPcSec && !isAppsSec && hasFile) ? View.VISIBLE : View.GONE);
        selBtnDelete.setVisibility(!isAppsSec ? View.VISIBLE : View.GONE);
        selBtnMore.setVisibility(cnt == 1 ? View.VISIBLE : View.GONE);
        boolean allSel = !shownItems.isEmpty() && cnt >= shownItems.size();
        selBtnAll.setImageDrawable(TalqaTheme.icon(this, "select_all", 22, allSel ? pal.accentText : pal.textStrong));
    }

    private boolean isWritableLocalDirView() {
        if (currentLocalDir == null) return false;
        if (SEC_FILES.equals(currentSection) || SEC_DOWNLOADS.equals(currentSection)) return true;
        return SEC_GALLERY.equals(currentSection) && activeGalleryAlbum != null
                && !"__all_media__".equals(activeGalleryAlbum.path)
                && !"__all_videos__".equals(activeGalleryAlbum.path);
    }

    private void syncPasteBarUi() {
        if (expPasteBar == null || expPasteBtn == null) return;
        if (clipPaths.isEmpty() || !isWritableLocalDirView()) {
            expPasteBar.setVisibility(View.GONE);
            return;
        }
        int n = clipPaths.size();
        expPasteBtn.setText("cut".equals(clipMode)
                ? t("Move Here (" + n + ")", "\u0646\u0642\u0644 \u0647\u0646\u0627 (" + n + ")")
                : t("Paste Here (" + n + ")", "\u0644\u0635\u0642 \u0647\u0646\u0627 (" + n + ")"));
        expPasteBar.setVisibility(View.VISIBLE);
    }

    private void copySelectedItems() {
        if (selectedPaths.isEmpty()) return;
        clipPaths.clear();
        clipPaths.addAll(selectedPaths);
        clipMode = "copy";
        int n = clipPaths.size();
        exitSelectionMode();
        syncPasteBarUi();
        Toast.makeText(this, t("Copied " + n + " item(s) — open destination folder and tap Paste",
                "\u062a\u0645 \u0646\u0633\u062e " + n + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0644\u0635\u0642"), Toast.LENGTH_SHORT).show();
    }

    private void cutSelectedItems() {
        if (selectedPaths.isEmpty()) return;
        clipPaths.clear();
        clipPaths.addAll(selectedPaths);
        clipMode = "cut";
        int n = clipPaths.size();
        exitSelectionMode();
        syncPasteBarUi();
        Toast.makeText(this, t("Cut " + n + " item(s) — open destination folder and tap Move Here",
                "\u062a\u0645 \u0642\u0635 " + n + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0646\u0642\u0644 \u0647\u0646\u0627"), Toast.LENGTH_SHORT).show();
    }

    private static File uniqueDestFile(File dir, String name) {
        File dst = new File(dir, name);
        if (!dst.exists()) return dst;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 999; i++) {
            File cand = new File(dir, stem + " (" + i + ")" + ext);
            if (!cand.exists()) return cand;
        }
        return new File(dir, stem + "_" + System.currentTimeMillis() + ext);
    }

    private static boolean copyRecursive(File src, File dst) {
        if (src == null || !src.exists()) return false;
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) return false;
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File ch : kids) {
                    if (!copyRecursive(ch, new File(dst, ch.getName()))) return false;
                }
            }
            return true;
        }
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return false;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File ch : kids) deleteRecursive(ch);
            }
        }
        return f.delete();
    }

    private void pasteClipboardHere() {
        if (clipPaths.isEmpty() || !isWritableLocalDirView()) return;
        pasteClipboardInto(currentLocalDir);
    }

    private void pasteClipboardInto(final File destDir) {
        if (clipPaths.isEmpty() || destDir == null || !destDir.isDirectory()) return;
        final List<String> sources = new ArrayList<>(clipPaths);
        final boolean isMove = "cut".equals(clipMode);
        Toast.makeText(this, isMove ? t("Moving...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0646\u0642\u0644...") : t("Copying...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0646\u0633\u062e..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                int ok = 0;
                List<String> scanPaths = new ArrayList<>();
                for (String p : sources) {
                    File src = new File(p);
                    if (!src.exists()) continue;
                    if (isMove && destDir.equals(src.getParentFile())) continue;
                    if (src.isDirectory() && destDir.getAbsolutePath().startsWith(src.getAbsolutePath() + File.separator)) continue;
                    File dst = uniqueDestFile(destDir, src.getName());
                    boolean done;
                    if (isMove) {
                        done = src.renameTo(dst);
                        if (!done && copyRecursive(src, dst)) {
                            deleteRecursive(src);
                            done = true;
                        }
                    } else {
                        done = copyRecursive(src, dst);
                    }
                    if (done) {
                        ok++;
                        scanPaths.add(dst.getAbsolutePath());
                        if (isMove) scanPaths.add(src.getAbsolutePath());
                    }
                }
                if (!scanPaths.isEmpty()) {
                    try {
                        android.media.MediaScannerConnection.scanFile(getApplicationContext(),
                                scanPaths.toArray(new String[0]), null, null);
                    } catch (Exception ignored) {}
                }
                final int doneCnt = ok;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!isAlive()) return;
                        if (isMove && doneCnt > 0) {
                            clipPaths.clear();
                            clipMode = "";
                        }
                        syncPasteBarUi();
                        refreshCurrentExplorer();
                        Toast.makeText(TalqaHubActivity.this,
                                (isMove ? t("Moved ", "\u062a\u0645 \u0646\u0642\u0644 ") : t("Pasted ", "\u062a\u0645 \u0644\u0635\u0642 ")) + doneCnt + " " + t("item(s) \u2713", "\u0639\u0646\u0635\u0631 \u2713"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void transferSelectedItems() {
        final List<TalqaHubData.FileItem> list = getSelectedItems();
        if (list.isEmpty()) return;
        final boolean fromPc = SEC_PC_FILES.equals(currentSection);
        Toast.makeText(this, fromPc ? t("Downloading from PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u0645\u064a\u0644 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631...") : t("Sending to PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                int ok = 0;
                for (TalqaHubData.FileItem it : list) {
                    if (it.isDir) continue;
                    if (fromPc) {
                        if (TalqaHubData.downloadPcFile(TalqaHubActivity.this, it.path, it.name) != null) ok++;
                    } else {
                        String upName = (it.pkgName != null && !it.pkgName.isEmpty())
                                ? (it.name.replaceAll("[^a-zA-Z0-9._-]", "_") + ".apk")
                                : it.name;
                        if (TalqaHubData.uploadFileToPc(TalqaHubActivity.this, new File(it.path), upName, currentPcDir)) ok++;
                    }
                }
                final int doneCnt = ok;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!isAlive()) return;
                        exitSelectionMode();
                        Toast.makeText(TalqaHubActivity.this,
                                doneCnt > 0
                                        ? (fromPc ? t("Downloaded " + doneCnt + " file(s) \u2713", "\u062a\u0645 \u062a\u062d\u0645\u064a\u0644 " + doneCnt + " \u0645\u0644\u0641 \u2713")
                                                  : t("Sent " + doneCnt + " file(s) to PC \u2713", "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 " + doneCnt + " \u0645\u0644\u0641 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713"))
                                        : t("Transfer failed", "\u0641\u0634\u0644 \u0627\u0644\u0646\u0642\u0644"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void shareSelectedItems() {
        List<TalqaHubData.FileItem> list = getSelectedItems();
        ArrayList<Uri> uris = new ArrayList<>();
        for (TalqaHubData.FileItem it : list) {
            if (!it.isDir && !it.isPc) {
                try { uris.add(ApkFileProvider.getUriForFile(new File(it.path))); } catch (Exception ignored) {}
            }
        }
        if (uris.isEmpty()) return;
        try {
            Intent i;
            if (uris.size() == 1) {
                i = new Intent(Intent.ACTION_SEND);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                i.setType("*/*");
                i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, t("Share", "\u0645\u0634\u0627\u0631\u0643\u0629")));
        } catch (Exception ignored) {}
    }

    private void confirmDeleteSelectedItems() {
        final List<TalqaHubData.FileItem> list = getSelectedItems();
        if (list.isEmpty()) return;
        final boolean onPc = SEC_PC_FILES.equals(currentSection);
        String title = onPc
                ? t("Delete " + list.size() + " item(s) on PC?", "\u062d\u0630\u0641 " + list.size() + " \u0639\u0646\u0635\u0631 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f")
                : t("Delete " + list.size() + " item(s)?", "\u062d\u0630\u0641 " + list.size() + " \u0639\u0646\u0635\u0631\u061f");
        String msg = list.size() == 1 ? list.get(0).name : (list.size() + " " + t("selected items will be permanently deleted.", "\u0639\u0646\u0635\u0631 \u0645\u062d\u062f\u062f \u0633\u064a\u062a\u0645 \u062d\u0630\u0641\u0647\u0645 \u0646\u0647\u0627\u0626\u064a\u0627\u064b."));
        showDlg(TalqaTheme.dialog(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(t("Delete", "\u062d\u0630\u0641"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                final List<TalqaHubData.FileItem> removed = new ArrayList<>();
                                List<String> scanPaths = new ArrayList<>();
                                for (TalqaHubData.FileItem it : list) {
                                    boolean ok = false;
                                    if (onPc) {
                                        try {
                                            org.json.JSONObject j = new org.json.JSONObject();
                                            j.put("path", it.path);
                                            ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-files/delete", j.toString());
                                        } catch (Exception ignored) {}
                                    } else {
                                        ok = deleteRecursive(new File(it.path));
                                        if (ok) scanPaths.add(it.path);
                                    }
                                    if (ok) removed.add(it);
                                }
                                if (!scanPaths.isEmpty()) {
                                    try {
                                        android.media.MediaScannerConnection.scanFile(getApplicationContext(),
                                                scanPaths.toArray(new String[0]), null, null);
                                    } catch (Exception ignored) {}
                                }
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (!isAlive()) return;
                                        rawItems.removeAll(removed);
                                        exitSelectionMode();
                                        applyFilterAndSort();
                                        Toast.makeText(TalqaHubActivity.this,
                                                t("Deleted " + removed.size() + " item(s) \u2713", "\u062a\u0645 \u062d\u0630\u0641 " + removed.size() + " \u0639\u0646\u0635\u0631 \u2713"),
                                                Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null));
    }

    // ==================== OPEN SECTIONS ====================

    private void openPhoneSection(String section) {
        exitSelectionMode();
        currentMode = MODE_PHONE;
        currentSection = section;
        activeGalleryAlbum = null;
        searchQuery = "";
        expSearchInput.setText("");
        if (homePullRefresh != null) homePullRefresh.setVisibility(View.GONE);
        phoneHomeScroll.setVisibility(View.GONE);
        pcHomeScroll.setVisibility(View.GONE);
        if (topBar != null) topBar.setVisibility(View.GONE);
        explorerWrap.setVisibility(View.VISIBLE);
        expUploadBtn.setVisibility(View.GONE);
        expCleanerBanner.setVisibility(View.GONE);
        if (expCleanerHeaderCard != null) expCleanerHeaderCard.setVisibility(View.GONE);
        if (expCrumbScroll != null) expCrumbScroll.setVisibility(View.GONE);
        subFilter = "all";

        if (SEC_GALLERY.equals(section)) {
            restoreLocationPrefs(VIEW_GRID, SORT_NEWEST);
            subFilter = "all";
            expTitle.setText(t("Gallery", "\u0627\u0644\u0645\u0639\u0631\u0636"));
            expAddBtn.setVisibility(View.GONE);
            expSubFilterScroll.setVisibility(View.GONE);
            applyViewMode();
            loadGalleryAlbumsAsync();
        } else if (SEC_DOWNLOADS.equals(section)) {
            expTitle.setText(t("Downloads", "\u0627\u0644\u062a\u0646\u0632\u064a\u0644\u0627\u062a"));
            expSubFilterScroll.setVisibility(View.GONE);
            expAddBtn.setVisibility(View.VISIBLE);
            openLocalDir(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
        } else if (SEC_DOCS.equals(section)) {
            restoreLocationPrefs(VIEW_LIST, SORT_NEWEST);
            subFilter = "all";
            expTitle.setText(t("Documents & Audio", "\u0627\u0644\u0645\u0633\u062a\u0646\u062f\u0627\u062a \u0648\u0627\u0644\u0635\u0648\u062a\u064a\u0627\u062a"));
            expAddBtn.setVisibility(View.GONE);
            setSubFilters(new String[][]{
                    {"all", t("All", "\u0627\u0644\u0643\u0644")},
                    {"pdf", "PDF"},
                    {"word", "Word / TXT"},
                    {"excel", "Excel"},
                    {"xml", "XML / JSON"},
                    {"audio", "MP3 / Audio"},
                    {"zip", "ZIP / RAR"}
            }, subFilter);
            applyViewMode();
            loadDocsAsync();
        } else if (SEC_FILES.equals(section)) {
            expTitle.setText(t("All Files", "\u0643\u0644 \u0627\u0644\u0645\u0644\u0641\u0627\u062a"));
            expSubFilterScroll.setVisibility(View.GONE);
            expAddBtn.setVisibility(View.VISIBLE);
            openLocalDir(Environment.getExternalStorageDirectory());
        } else if (SEC_CLEANER.equals(section)) {
            restoreLocationPrefs(VIEW_GRID, SORT_LARGEST);
            cleanerTab = "all";
            expTitle.setText(t("Smart Storage Cleaner", "\u0645\u0646\u0638\u0651\u0641 \u0627\u0644\u0645\u0633\u0627\u062d\u0629 \u0627\u0644\u0630\u0643\u064a"));
            expAddBtn.setVisibility(View.GONE);
            expSubFilterScroll.setVisibility(View.GONE);
            if (expCleanerHeaderCard != null) expCleanerHeaderCard.setVisibility(View.GONE);
            applyViewMode();
            loadCleanerAsync();
        } else if (SEC_APPS.equals(section)) {
            restoreLocationPrefs(VIEW_GRID, SORT_NAME);
            appsUserOnly = true;
            expTitle.setText(t("Apps (APK)", "\u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a"));
            expAddBtn.setVisibility(View.GONE);
            setSubFilters(new String[][]{
                    {"user", t("User Apps", "\u062a\u0637\u0628\u064a\u0642\u0627\u062a\u064a")},
                    {"all", t("All Apps", "\u0643\u0644 \u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a")}
            }, "user");
            applyViewMode();
            loadAppsAsync();
        }
    }

    private void setSubFilters(final String[][] tabs, final String activeKey) {
        expSubFilterScroll.setVisibility(View.VISIBLE);
        expSubFilterRow.removeAllViews();
        for (final String[] tb : tabs) {
            boolean act = tb[0].equals(activeKey);
            TextView pill = new TextView(this);
            pill.setText(tb[1]);
            pill.setTextColor(act ? pal.textStrong : pal.textSoft);
            pill.setTextSize(12f);
            pill.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
            pill.setPadding(dp(13), dp(6), dp(13), dp(6));
            pill.setBackground(TalqaTheme.ripple(
                    act ? TalqaTheme.calmActivePill(this, pal, 99) : TalqaTheme.surfacePill(this, pal, 99),
                    pal.ripple));
            pill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (SEC_GALLERY.equals(currentSection)) {
                        subFilter = tb[0];
                        setSubFilters(tabs, subFilter);
                        if (activeGalleryAlbum != null
                                && !"__all_media__".equals(activeGalleryAlbum.path)
                                && !"__all_videos__".equals(activeGalleryAlbum.path)) {
                            applyFilterAndSort();
                        } else {
                            loadGalleryAsync();
                        }
                    } else if (SEC_DOCS.equals(currentSection)) {
                        subFilter = tb[0];
                        setSubFilters(tabs, subFilter);
                        loadDocsAsync();
                    } else if (SEC_APPS.equals(currentSection)) {
                        appsUserOnly = "user".equals(tb[0]);
                        setSubFilters(tabs, tb[0]);
                        loadAppsAsync();
                    } else if (SEC_CLEANER.equals(currentSection)) {
                        cleanerTab = tb[0];
                        setSubFilters(tabs, cleanerTab);
                        showCleanerTabItems();
                    } else if (SEC_DOWNLOADS.equals(currentSection) || SEC_FILES.equals(currentSection) || SEC_PC_FILES.equals(currentSection)) {
                        subFilter = tb[0];
                        setSubFilters(tabs, subFilter);
                        applyFilterAndSort();
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(7));
            expSubFilterRow.addView(pill, lp);
        }
    }

    private void showLoadingState(String msg) {
        rawItems.clear();
        shownItems.clear();
        displayRows.clear();
        itemAdapter.notifyDataSetChanged();
        expEmptyTxt.setText(msg);
        expEmptyTxt.setVisibility(View.VISIBLE);
    }

    private void loadGalleryAlbumsAsync() {
        if (expAlbumsContainer != null) expAlbumsContainer.removeAllViews();
        expEmptyTxt.setText(t("Loading gallery...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u0645\u0639\u0631\u0636..."));
        expEmptyTxt.setVisibility(View.VISIBLE);
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.AlbumItem> list = TalqaHubData.loadGalleryAlbums(TalqaHubActivity.this);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!isAlive() || !isShowingGalleryAlbums()) return;
                        rawAlbums.clear();
                        rawAlbums.addAll(list);
                        expPathSub.setText(rawAlbums.size() + " " + t("albums", "\u0623\u0644\u0628\u0648\u0645"));
                        renderGalleryAlbums();
                    }
                });
            }
        });
    }

    private void renderGalleryAlbums() {
        if (expAlbumsContainer == null) return;
        expAlbumsContainer.removeAllViews();
        if (rawAlbums.isEmpty()) {
            expEmptyTxt.setText(t("No photos or videos in Gallery", "\u0644\u0627 \u062a\u0648\u062c\u062f \u0635\u0648\u0631 \u0623\u0648 \u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a \u0641\u064a \u0627\u0644\u0645\u0639\u0631\u0636"));
            expEmptyTxt.setVisibility(View.VISIBLE);
            return;
        }

        int totalCount = 0;
        int vidCount = 0;
        TalqaHubData.AlbumItem newestAny = rawAlbums.get(0);
        TalqaHubData.AlbumItem newestVid = null;
        TalqaHubData.AlbumItem camAlb = null;
        TalqaHubData.AlbumItem shotAlb = null;

        for (TalqaHubData.AlbumItem a : rawAlbums) {
            totalCount += a.count;
            vidCount += a.videoCount;
            String lp = a.path.toLowerCase(Locale.US);
            if (camAlb == null && lp.endsWith("/dcim/camera")) camAlb = a;
            if (shotAlb == null && (lp.endsWith("/pictures/screenshots") || lp.endsWith("/dcim/screenshots"))) shotAlb = a;
            if (a.videoCount > 0 || a.coverIsVideo) {
                long tA = a.latestVideoTime > 0 ? a.latestVideoTime : a.latestTime;
                long tBest = newestVid != null ? (newestVid.latestVideoTime > 0 ? newestVid.latestVideoTime : newestVid.latestTime) : -1L;
                if (newestVid == null || tA > tBest) newestVid = a;
            }
        }
        if (newestVid == null) newestVid = newestAny;

        List<TalqaHubData.AlbumItem> topList = new ArrayList<>();
        if (totalCount > 0) {
            TalqaHubData.AlbumItem allMedia = new TalqaHubData.AlbumItem();
            allMedia.name = t("All Media", "\u0643\u0644 \u0627\u0644\u0635\u0648\u0631 \u0648\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a");
            allMedia.path = "__all_media__";
            allMedia.count = totalCount;
            allMedia.coverPath = newestAny.coverPath;
            allMedia.coverIsVideo = newestAny.coverIsVideo;
            allMedia.latestTime = newestAny.latestTime;
            topList.add(allMedia);
        }
        if (camAlb != null) topList.add(camAlb);
        if (vidCount > 0 && newestVid != null) {
            TalqaHubData.AlbumItem allVids = new TalqaHubData.AlbumItem();
            allVids.name = t("Videos", "\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a");
            allVids.path = "__all_videos__";
            allVids.count = vidCount;
            allVids.coverPath = !newestVid.videoCoverPath.isEmpty() ? newestVid.videoCoverPath : newestVid.coverPath;
            allVids.coverIsVideo = true;
            allVids.latestTime = newestVid.latestVideoTime > 0 ? newestVid.latestVideoTime : newestVid.latestTime;
            topList.add(allVids);
        }
        if (shotAlb != null) topList.add(shotAlb);

        String camKey = camAlb != null ? camAlb.path.toLowerCase(Locale.US) : "";
        String shotKey = shotAlb != null ? shotAlb.path.toLowerCase(Locale.US) : "";
        List<TalqaHubData.AlbumItem> moreList = new ArrayList<>();
        for (TalqaHubData.AlbumItem a : rawAlbums) {
            String lp = a.path.toLowerCase(Locale.US);
            if (lp.equals(camKey) || lp.equals(shotKey)) continue;
            moreList.add(a);
        }

        if (!searchQuery.isEmpty()) {
            List<TalqaHubData.AlbumItem> ft = new ArrayList<>();
            for (TalqaHubData.AlbumItem a : topList) {
                if (a.name.toLowerCase(Locale.US).contains(searchQuery)) ft.add(a);
            }
            topList = ft;
            List<TalqaHubData.AlbumItem> fm = new ArrayList<>();
            for (TalqaHubData.AlbumItem a : moreList) {
                if (a.name.toLowerCase(Locale.US).contains(searchQuery)) fm.add(a);
            }
            moreList = fm;
        }

        Collections.sort(moreList, new Comparator<TalqaHubData.AlbumItem>() {
            @Override public int compare(TalqaHubData.AlbumItem a, TalqaHubData.AlbumItem b) {
                if (sortMode == SORT_OLDEST) return Long.compare(a.latestTime, b.latestTime);
                if (sortMode == SORT_LARGEST) return Integer.compare(b.count, a.count);
                if (sortMode == SORT_NAME) return a.name.compareToIgnoreCase(b.name);
                if (sortMode == SORT_NAME_DESC) return b.name.compareToIgnoreCase(a.name);
                return Long.compare(b.latestTime, a.latestTime);
            }
        });

        if (topList.isEmpty() && moreList.isEmpty()) {
            expEmptyTxt.setText(t("No matching albums", "\u0644\u0627 \u062a\u0648\u062c\u062f \u0623\u0644\u0628\u0648\u0645\u0627\u062a \u0645\u0637\u0627\u0628\u0642\u0629"));
            expEmptyTxt.setVisibility(View.VISIBLE);
            return;
        }
        expEmptyTxt.setVisibility(View.GONE);

        if (!topList.isEmpty()) {
            expAlbumsContainer.addView(makeAlbumSectionHeader(t("Albums", "\u0627\u0644\u0623\u0644\u0628\u0648\u0645\u0627\u062a"), topList.size()));
            addAlbumsSectionViews(topList);
        }
        if (!moreList.isEmpty()) {
            LinearLayout hdr = makeAlbumSectionHeader(t("More Albums", "\u0627\u0644\u0645\u0632\u064a\u062f \u0645\u0646 \u0627\u0644\u0623\u0644\u0628\u0648\u0645\u0627\u062a"), moreList.size());
            if (!topList.isEmpty()) {
                LinearLayout.LayoutParams hlp = (LinearLayout.LayoutParams) hdr.getLayoutParams();
                if (hlp == null) hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hlp.topMargin = dp(10);
                hdr.setLayoutParams(hlp);
            }
            expAlbumsContainer.addView(hdr);
            addAlbumsSectionViews(moreList);
        }
    }

    private LinearLayout makeAlbumSectionHeader(String title, int count) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(4), dp(2), dp(10));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(pal.textStrong);
        tv.setTextSize(15f);
        tv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        row.addView(tv);

        TextView pill = new TextView(this);
        pill.setText(String.valueOf(count));
        pill.setTextColor(pal.muted);
        pill.setTextSize(11f);
        pill.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        pill.setPadding(dp(8), dp(2), dp(8), dp(2));
        pill.setBackground(TalqaTheme.surfacePill(this, pal, 99));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMarginStart(dp(8));
        row.addView(pill, plp);
        return row;
    }

    private void addAlbumsSectionViews(List<TalqaHubData.AlbumItem> list) {
        if (viewMode == VIEW_LIST) {
            for (final TalqaHubData.AlbumItem alb : list) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                row.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 11), pal.ripple));

                FrameLayout thumbBox = new FrameLayout(this);
                thumbBox.setBackground(TalqaTheme.card(this, pal.thumbBg, 10));
                if (Build.VERSION.SDK_INT >= 21) thumbBox.setClipToOutline(true);
                ImageView iv = new ImageView(this);
                bindAlbumCoverAsync(iv, alb.coverPath, alb.coverIsVideo, dp(96));
                thumbBox.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(46), dp(46));
                tlp.setMarginEnd(dp(11));
                row.addView(thumbBox, tlp);

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView nameTv = new TextView(this);
                nameTv.setText(alb.name);
                nameTv.setTextColor(pal.textStrong);
                nameTv.setTextSize(13.5f);
                nameTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(nameTv);

                TextView cntTv = new TextView(this);
                String numStr = java.text.NumberFormat.getIntegerInstance(Locale.US).format(alb.count);
                String albDt = TalqaHubData.fmtDateTime(alb.latestTime, isAr(), false);
                cntTv.setText(numStr + " " + (alb.count == 1 ? t("item", "\u0639\u0646\u0635\u0631") : t("items", "\u0639\u0646\u0635\u0631"))
                        + (albDt.isEmpty() ? "" : ("  \u00b7  " + albDt)));
                cntTv.setTextColor(pal.muted);
                cntTv.setTextSize(11.5f);
                cntTv.setSingleLine(true);
                cntTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(cntTv);
                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                ImageView chev = new ImageView(this);
                chev.setImageDrawable(TalqaTheme.icon(this, "chevron_right", 16, pal.muted));
                row.addView(chev, new LinearLayout.LayoutParams(dp(18), dp(18)));

                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openGalleryAlbum(alb); }
                });
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(2);
                expAlbumsContainer.addView(row, rlp);
            }
            return;
        }

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int cols = (viewMode == VIEW_COMPACT) ? 4 : (viewMode == VIEW_LARGE ? 2 : 3);
        int gap = dp(cols == 4 ? 8 : (cols == 2 ? 14 : 10));
        int coverSize = Math.max(dp(68), (screenW - dp(24) - gap * (cols - 1)) / cols);
        for (int i = 0; i < list.size(); i += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c < cols - 1) cellLp.setMarginEnd(gap);
                if (idx >= list.size()) {
                    View spacer = new View(this);
                    row.addView(spacer, cellLp);
                    continue;
                }
                final TalqaHubData.AlbumItem alb = list.get(idx);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 14), pal.ripple));
                card.setPadding(0, 0, 0, dp(4));

                FrameLayout coverBox = new FrameLayout(this);
                coverBox.setBackground(TalqaTheme.card(this, pal.thumbBg, 14));
                if (Build.VERSION.SDK_INT >= 21) {
                    coverBox.setClipToOutline(true);
                    coverBox.setElevation(dp(2));
                }
                ImageView iv = new ImageView(this);
                bindAlbumCoverAsync(iv, alb.coverPath, alb.coverIsVideo, dp(220));
                coverBox.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                if (alb.coverIsVideo) {
                    ImageView vBadge = new ImageView(this);
                    vBadge.setImageDrawable(sfIcon("video", 12, "#FFFFFF"));
                    vBadge.setPadding(dp(4), dp(3), dp(4), dp(3));
                    vBadge.setBackground(makeCard("#A6000000", 7));
                    FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(dp(20), dp(18), Gravity.BOTTOM | Gravity.END);
                    vlp.bottomMargin = dp(5);
                    vlp.setMarginEnd(dp(5));
                    coverBox.addView(vBadge, vlp);
                }

                card.addView(coverBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverSize));

                TextView nameTv = new TextView(this);
                nameTv.setText(alb.name);
                nameTv.setTextColor(pal.textStrong);
                nameTv.setTextSize(12f);
                nameTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                nameTv.setGravity(Gravity.CENTER_HORIZONTAL);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                nlp.topMargin = dp(6);
                card.addView(nameTv, nlp);

                TextView cntTv = new TextView(this);
                String numStr = java.text.NumberFormat.getIntegerInstance(Locale.US).format(alb.count);
                cntTv.setText(numStr + " " + (alb.count == 1 ? t("item", "\u0639\u0646\u0635\u0631") : t("items", "\u0639\u0646\u0635\u0631")));
                cntTv.setTextColor(pal.muted);
                cntTv.setTextSize(10.5f);
                cntTv.setSingleLine(true);
                cntTv.setGravity(Gravity.CENTER_HORIZONTAL);
                card.addView(cntTv);

                String albDt = TalqaHubData.fmtDateTime(alb.latestTime, isAr(), viewMode == VIEW_COMPACT);
                if (!albDt.isEmpty()) {
                    TextView albTimeTv = new TextView(this);
                    albTimeTv.setText(albDt);
                    albTimeTv.setTextColor(pal.muted);
                    albTimeTv.setTextSize(9.5f);
                    albTimeTv.setSingleLine(true);
                    albTimeTv.setEllipsize(TextUtils.TruncateAt.END);
                    albTimeTv.setGravity(Gravity.CENTER_HORIZONTAL);
                    card.addView(albTimeTv);
                }

                card.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openGalleryAlbum(alb); }
                });
                row.addView(card, cellLp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(14);
            expAlbumsContainer.addView(row, rowLp);
        }
    }

    private void bindAlbumCoverAsync(final ImageView iv, final String coverPath, final boolean isVideo, final int reqPx) {
        final String key = "alb:" + coverPath;
        iv.setTag(key);
        if (coverPath == null || coverPath.isEmpty()) {
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageDrawable(sfIcon("image", 22, "#787F90"));
            return;
        }
        Bitmap cached = thumbCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(cached);
            return;
        }
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageDrawable(sfIcon(isVideo ? "video" : "image", 20, "#787F90"));
        thumbExec.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = TalqaHubData.decodeThumb(coverPath, isVideo, reqPx);
                if (bmp != null) {
                    thumbCache.put(key, bmp);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (key.equals(iv.getTag())) {
                                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                iv.setImageBitmap(bmp);
                            }
                        }
                    });
                }
            }
        });
    }

    private void openGalleryAlbum(TalqaHubData.AlbumItem alb) {
        exitSelectionMode();
        activeGalleryAlbum = alb;
        restoreLocationPrefs(VIEW_GRID, SORT_NEWEST);
        if (expCrumbScroll != null) expCrumbScroll.setVisibility(View.GONE);
        searchQuery = "";
        expSearchInput.setText("");
        expTitle.setText(alb.name);
        if ("__all_media__".equals(alb.path)) {
            subFilter = "all";
            setSubFilters(new String[][]{
                    {"all", t("All", "\u0627\u0644\u0643\u0644")},
                    {"photos", t("Photos", "\u0627\u0644\u0635\u0648\u0631")},
                    {"videos", t("Videos", "\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a")}
            }, subFilter);
            applyViewMode();
            loadGalleryAsync();
        } else if ("__all_videos__".equals(alb.path)) {
            subFilter = "videos";
            expSubFilterScroll.setVisibility(View.GONE);
            applyViewMode();
            loadGalleryAsync();
        } else {
            subFilter = "all";
            if (alb.videoCount > 0 && alb.videoCount < alb.count) {
                setSubFilters(new String[][]{
                        {"all", t("All", "\u0627\u0644\u0643\u0644")},
                        {"photos", t("Photos", "\u0627\u0644\u0635\u0648\u0631")},
                        {"videos", t("Videos", "\u0627\u0644\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a")}
                }, subFilter);
            } else {
                expSubFilterScroll.setVisibility(View.GONE);
            }
            applyViewMode();
            openGalleryFolderAlbumAsync(new File(alb.path));
        }
    }

    private void openGalleryFolderAlbumAsync(final File dir) {
        final int gen = dirLoadGen.incrementAndGet();
        currentLocalDir = dir;
        showLoadingState(t("Loading album...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u0623\u0644\u0628\u0648\u0645..."));
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> list = TalqaHubData.loadAlbumDirectoryMedia(dir);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!isAlive() || gen != dirLoadGen.get() || !SEC_GALLERY.equals(currentSection) || activeGalleryAlbum == null) return;
                        rawItems.clear();
                        rawItems.addAll(list);
                        expPathSub.setText(list.size() + " " + (list.size() == 1 ? t("item", "\u0639\u0646\u0635\u0631") : t("items", "\u0639\u0646\u0635\u0631")));
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private void loadGalleryAsync() {
        showLoadingState(t("Loading gallery...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u0645\u0639\u0631\u0636..."));
        final String f = subFilter;
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> list = TalqaHubData.loadGallery(TalqaHubActivity.this, f, 1500);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!SEC_GALLERY.equals(currentSection) || activeGalleryAlbum == null) return;
                        rawItems.clear();
                        rawItems.addAll(list);
                        expPathSub.setText(list.size() + " " + t("items", "\u0639\u0646\u0635\u0631"));
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private void loadDocsAsync() {
        showLoadingState(t("Loading documents...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u0645\u0633\u062a\u0646\u062f\u0627\u062a..."));
        final String f = subFilter;
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> list = TalqaHubData.loadDocuments(TalqaHubActivity.this, f);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!SEC_DOCS.equals(currentSection)) return;
                        rawItems.clear();
                        rawItems.addAll(list);
                        expPathSub.setText(list.size() + " " + t("files", "\u0645\u0644\u0641"));
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private void openLocalDir(final File dir) {
        exitSelectionMode();
        final int gen = dirLoadGen.incrementAndGet();
        currentLocalDir = dir;
        subFilter = "all";
        int defSort = SEC_DOWNLOADS.equals(currentSection) ? SORT_NEWEST : SORT_NAME;
        restoreLocationPrefs(VIEW_GRID, defSort);
        applyViewMode();
        renderBreadcrumbs(dir.getAbsolutePath(), false);
        String rootPath = Environment.getExternalStorageDirectory().getAbsolutePath();
        String disp = dir.getAbsolutePath().replace(rootPath, t("Phone", "\u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644"));
        expPathSub.setText(disp);
        showLoadingState(t("Loading folder...", "\u062c\u0627\u0631\u064a \u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f..."));
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> list = TalqaHubData.loadDirectory(dir);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!isAlive() || gen != dirLoadGen.get()) return;
                        rawItems.clear();
                        rawItems.addAll(list);
                        syncFolderMediaFilterPills();
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private void loadAppsAsync() {
        showLoadingState(t("Loading installed apps...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a..."));
        final boolean uOnly = appsUserOnly;
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> list = TalqaHubData.loadApps(TalqaHubActivity.this, uOnly);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!SEC_APPS.equals(currentSection)) return;
                        rawItems.clear();
                        rawItems.addAll(list);
                        expPathSub.setText(list.size() + " " + t("apps", "\u062a\u0637\u0628\u064a\u0642"));
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    private void loadCleanerAsync() {
        showLoadingState(t("Scanning all phone storage...", "\u062c\u0627\u0631\u064a \u0641\u062d\u0635 \u0645\u0633\u0627\u062d\u0629 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644 \u0628\u0627\u0644\u0643\u0627\u0645\u0644..."));
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.CleanerResult res = TalqaHubData.scanCleaner();
                cachedCleaner = res;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!isAlive() || !SEC_CLEANER.equals(currentSection)) return;
                        showCleanerTabItems();
                    }
                });
            }
        });
    }

    private void addCleanerSeg(LinearLayout track, float weight, String hex, boolean dim, final String targetCat) {
        if (weight <= 0f) return;
        View seg = new View(this);
        seg.setBackgroundColor(Color.parseColor(hex));
        seg.setAlpha(dim ? 0.28f : 1.0f);
        if (targetCat != null) {
            seg.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cleanerTab = targetCat.equals(cleanerTab) ? "all" : targetCat;
                    showCleanerTabItems();
                }
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        lp.setMarginEnd(dp(1));
        track.addView(seg, lp);
    }

    private void addCleanerCatPill(final String id, String dotHex, String label, String sizeLabel) {
        boolean act = id.equals(cleanerTab);
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(11), dp(6), dp(11), dp(6));
        pill.setBackground(TalqaTheme.ripple(
                act ? TalqaTheme.calmActivePill(this, pal, 99) : TalqaTheme.surfacePill(this, pal, 99),
                pal.ripple));

        if (dotHex != null && !dotHex.isEmpty()) {
            View dot = new View(this);
            dot.setBackground(makeCard(dotHex, 99));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
            dlp.setMarginEnd(dp(6));
            pill.addView(dot, dlp);
        }

        TextView lblTv = new TextView(this);
        lblTv.setText(label);
        lblTv.setTextColor(act ? pal.textStrong : pal.textSoft);
        lblTv.setTextSize(12f);
        lblTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        pill.addView(lblTv);

        if (sizeLabel != null && !sizeLabel.isEmpty()) {
            TextView szTv = new TextView(this);
            szTv.setText(sizeLabel);
            szTv.setTextColor(act ? pal.accentText : pal.muted);
            szTv.setTextSize(11f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.setMarginStart(dp(5));
            pill.addView(szTv, slp);
        }

        pill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cleanerTab = id;
                showCleanerTabItems();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(7));
        expSubFilterRow.addView(pill, lp);
    }

    private void renderCleanerHeaderAndPills() {
        if (cachedCleaner == null || expCleanerHeaderCard == null) return;
        TalqaHubData.CleanerResult r = cachedCleaner;
        expCleanerHeaderCard.removeAllViews();
        expCleanerHeaderCard.setVisibility(View.VISIBLE);

        // Top row: "50.6 GB of 64 GB · 79%" + "13.4 GB free"
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        int pct = r.totalBytes > 0 ? Math.min(100, Math.round((r.usedBytes / (float) r.totalBytes) * 100f)) : 0;
        TextView usedTv = new TextView(this);
        usedTv.setText(r.totalBytes > 0
                ? (TalqaHubData.fmtAndroidStorage(r.usedBytes, false) + " " + t("of", "\u0645\u0646") + " " + TalqaHubData.fmtAndroidStorage(r.totalBytes, true) + " \u00b7 " + pct + "%")
                : TalqaHubData.fmtAndroidStorage(r.scannedTotalBytes, false));
        usedTv.setTextColor(pal.textStrong);
        usedTv.setTextSize(13f);
        usedTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        top.addView(usedTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView freeTv = new TextView(this);
        freeTv.setText(r.totalBytes > 0
                ? (TalqaHubData.fmtAndroidStorage(r.freeBytes, false) + " " + t("free", "\u0645\u062a\u0627\u062d"))
                : (r.allFiles.size() + " " + t("files", "\u0645\u0644\u0641")));
        freeTv.setTextColor(pal.text);
        freeTv.setTextSize(11f);
        freeTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        freeTv.setPadding(dp(9), dp(3), dp(9), dp(3));
        freeTv.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        top.addView(freeTv);
        expCleanerHeaderCard.addView(top);

        // Colored multi-segment storage track
        FrameLayout trackWrap = new FrameLayout(this);
        trackWrap.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        if (Build.VERSION.SDK_INT >= 21) trackWrap.setClipToOutline(true);
        LinearLayout.LayoutParams twLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(9));
        twLp.topMargin = dp(9);
        twLp.bottomMargin = dp(8);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        float tot = r.totalBytes > 0 ? (float) r.totalBytes : Math.max(1f, (float) r.scannedTotalBytes);
        boolean filteringCat = !"all".equals(cleanerTab) && !"dups".equals(cleanerTab);
        if (r.videoBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.videoBytes / tot), "#F43F5E", filteringCat && !"video".equals(cleanerTab), "video");
        if (r.imageBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.imageBytes / tot), "#FB923C", filteringCat && !"image".equals(cleanerTab), "image");
        if (r.audioBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.audioBytes / tot), "#EC4899", filteringCat && !"audio".equals(cleanerTab), "audio");
        if (r.docBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.docBytes / tot), "#EAB308", filteringCat && !"doc".equals(cleanerTab), "doc");
        if (r.appBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.appBytes / tot), "#A855F7", filteringCat && !"app".equals(cleanerTab), "app");
        if (r.miscBytes > 0) addCleanerSeg(track, Math.max(0.015f, r.miscBytes / tot), "#A8A29E", filteringCat && !"misc".equals(cleanerTab), "misc");
        if (r.systemBytes > 0) addCleanerSeg(track, r.systemBytes / tot, "#52525B", filteringCat, null);
        if (r.freeBytes > 0) addCleanerSeg(track, r.freeBytes / tot, pal.dark ? "#27272A" : "#CBD5E1", filteringCat, null);
        trackWrap.addView(track, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        expCleanerHeaderCard.addView(trackWrap, twLp);

        // Bottom meta line: System & Apps vs Scanned User Files
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        TextView sysTv = new TextView(this);
        sysTv.setText(t("System & Apps", "\u0627\u0644\u0646\u0638\u0627\u0645 \u0648\u0627\u0644\u062a\u0637\u0628\u064a\u0642\u0627\u062a") + " \u00b7 " + TalqaHubData.fmtAndroidStorage(r.systemBytes, false));
        sysTv.setTextColor(pal.muted);
        sysTv.setTextSize(10.5f);
        meta.addView(sysTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView scTv = new TextView(this);
        scTv.setText(t("User Files", "\u0645\u0644\u0641\u0627\u062a \u0627\u0644\u0645\u0633\u062a\u062e\u062f\u0645") + " \u00b7 " + TalqaHubData.fmtBytes(r.scannedTotalBytes));
        scTv.setTextColor(pal.muted);
        scTv.setTextSize(10.5f);
        meta.addView(scTv);
        expCleanerHeaderCard.addView(meta);

        // Colored category filter pills
        expSubFilterScroll.setVisibility(View.VISIBLE);
        expSubFilterRow.removeAllViews();
        addCleanerCatPill("all", "", t("All", "\u0627\u0644\u0643\u0644"), TalqaHubData.fmtBytes(r.scannedTotalBytes));
        if (r.videoCount > 0) addCleanerCatPill("video", "#F43F5E", t("Videos", "\u0641\u064a\u062f\u064a\u0648"), TalqaHubData.fmtBytes(r.videoBytes));
        if (r.imageCount > 0) addCleanerCatPill("image", "#FB923C", t("Photos", "\u0635\u0648\u0631"), TalqaHubData.fmtBytes(r.imageBytes));
        if (r.audioCount > 0) addCleanerCatPill("audio", "#EC4899", t("Audio", "\u0635\u0648\u062a\u064a\u0627\u062a"), TalqaHubData.fmtBytes(r.audioBytes));
        if (r.docCount > 0) addCleanerCatPill("doc", "#EAB308", t("Docs", "\u0645\u0633\u062a\u0646\u062f\u0627\u062a"), TalqaHubData.fmtBytes(r.docBytes));
        if (r.appCount > 0) addCleanerCatPill("app", "#A855F7", t("APKs", "\u062d\u0632\u0645 APK"), TalqaHubData.fmtBytes(r.appBytes));
        if (r.miscCount > 0) addCleanerCatPill("misc", "#A8A29E", t("Other", "\u0623\u062e\u0631\u0649"), TalqaHubData.fmtBytes(r.miscBytes));
        addCleanerCatPill("dups", "#22D3EE", t("Duplicates", "\u0627\u0644\u0645\u0643\u0631\u0631\u0629"),
                r.duplicateBytes > 0 ? TalqaHubData.fmtBytes(r.duplicateBytes) : String.valueOf(r.duplicateExtras.size()));
    }

    private void showCleanerTabItems() {
        if (cachedCleaner == null) return;
        renderCleanerHeaderAndPills();
        rawItems.clear();
        if ("dups".equals(cleanerTab)) {
            rawItems.addAll(cachedCleaner.duplicateExtras);
            expPathSub.setText(cachedCleaner.duplicateExtras.size() + " " + t("duplicate copies", "\u0646\u0633\u062e \u0645\u0643\u0631\u0631\u0629") + " \u00b7 " + TalqaHubData.fmtBytes(cachedCleaner.duplicateBytes));
            if (!cachedCleaner.duplicateExtras.isEmpty()) {
                expCleanerBanner.setVisibility(View.VISIBLE);
                expCleanerSummary.setText(t("Reclaim ", "\u0648\u0641\u0651\u0631 ") + TalqaHubData.fmtBytes(cachedCleaner.duplicateBytes) + " (" + cachedCleaner.duplicateExtras.size() + ")");
            } else {
                expCleanerBanner.setVisibility(View.GONE);
            }
        } else if ("all".equals(cleanerTab)) {
            rawItems.addAll(cachedCleaner.allFiles);
            expPathSub.setText(cachedCleaner.allFiles.size() + " " + t("largest files", "\u0623\u0643\u0628\u0631 \u0627\u0644\u0645\u0644\u0641\u0627\u062a") + " \u00b7 " + TalqaHubData.fmtBytes(cachedCleaner.scannedTotalBytes));
            expCleanerBanner.setVisibility(View.GONE);
        } else {
            long catBytes = 0L;
            for (TalqaHubData.FileItem it : cachedCleaner.allFiles) {
                if (cleanerTab.equals(it.cleanerCat)) {
                    rawItems.add(it);
                    catBytes += it.size;
                }
            }
            expPathSub.setText(rawItems.size() + " " + t("files", "\u0645\u0644\u0641") + " \u00b7 " + TalqaHubData.fmtBytes(catBytes));
            expCleanerBanner.setVisibility(View.GONE);
        }
        applyFilterAndSort();
    }

    private void confirmCleanDuplicates() {
        if (cachedCleaner == null || cachedCleaner.duplicateExtras.isEmpty()) return;
        final List<TalqaHubData.FileItem> toDel = new ArrayList<>(cachedCleaner.duplicateExtras);
        TalqaTheme.dialog(this)
                .setTitle(t("Delete Duplicate Copies?", "\u062d\u0630\u0641 \u0627\u0644\u0646\u0633\u062e \u0627\u0644\u0645\u0643\u0631\u0631\u0629\u061f"))
                .setMessage(t("Will delete ", "\u0633\u064a\u062a\u0645 \u062d\u0630\u0641 ") + toDel.size() + " " + t("extra duplicate files and keep every original.", "\u0645\u0644\u0641 \u0645\u0643\u0631\u0631 \u0645\u0639 \u0627\u0644\u0627\u062d\u062a\u0641\u0627\u0638 \u0628\u0627\u0644\u0646\u0633\u062e\u0629 \u0627\u0644\u0623\u0635\u0644\u064a\u0629."))
                .setPositiveButton(t("Delete", "\u062d\u0630\u0641"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                int ok = 0;
                                for (TalqaHubData.FileItem it : toDel) {
                                    if (new File(it.path).delete()) ok++;
                                }
                                final int done = ok;
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        Toast.makeText(TalqaHubActivity.this, t("Cleaned ", "\u062a\u0645 \u062d\u0630\u0641 ") + done + " " + t("duplicates ✓", "\u0645\u0644\u0641 \u0645\u0643\u0631\u0631 \u2713"), Toast.LENGTH_SHORT).show();
                                        loadCleanerAsync();
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                .show();
    }

    // ==================== PC FILE BROWSER ====================

    private void openPcDir(final String pcPath) {
        exitSelectionMode();
        boolean enteringPcBrowser = !SEC_PC_FILES.equals(currentSection);
        currentMode = MODE_PC;
        currentSection = SEC_PC_FILES;
        currentPcDir = pcPath;
        searchQuery = "";
        expSearchInput.setText("");
        if (homePullRefresh != null) homePullRefresh.setVisibility(View.GONE);
        phoneHomeScroll.setVisibility(View.GONE);
        pcHomeScroll.setVisibility(View.GONE);
        if (topBar != null) topBar.setVisibility(View.GONE);
        explorerWrap.setVisibility(View.VISIBLE);
        expSubFilterScroll.setVisibility(View.GONE);
        expCleanerBanner.setVisibility(View.GONE);
        if (expCleanerHeaderCard != null) expCleanerHeaderCard.setVisibility(View.GONE);
        expAddBtn.setVisibility(View.VISIBLE);
        expUploadBtn.setVisibility(View.VISIBLE);
        subFilter = "all";
        restoreLocationPrefs(VIEW_GRID, SORT_NAME);
        applyViewMode();
        renderBreadcrumbs(pcPath, true);

        String leaf = pcPath;
        int sep = Math.max(pcPath.lastIndexOf('\\'), pcPath.lastIndexOf('/'));
        if (sep >= 0 && sep < pcPath.length() - 1) leaf = pcPath.substring(sep + 1);
        expTitle.setText(leaf);
        expPathSub.setText(pcPath);
        showLoadingState(t("Loading PC folder...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0645\u062c\u0644\u062f \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."));

        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.PcListResult res = TalqaHubData.fetchPcList(TalqaHubActivity.this, pcPath);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (expPullRefresh != null) expPullRefresh.finishRefreshing();
                        if (!SEC_PC_FILES.equals(currentSection)) return;
                        if (!res.ok) {
                            expEmptyTxt.setText(res.error != null && !res.error.isEmpty() ? res.error : t("Cannot open PC folder", "\u062a\u0639\u0630\u0631 \u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f"));
                            expEmptyTxt.setVisibility(View.VISIBLE);
                            return;
                        }
                        currentPcDir = res.path;
                        currentPcParent = res.parent;
                        renderBreadcrumbs(res.path, true);
                        expPathSub.setText(res.path + "  ·  " + res.items.size() + " " + t("items", "\u0639\u0646\u0635\u0631"));
                        rawItems.clear();
                        rawItems.addAll(res.items);
                        syncFolderMediaFilterPills();
                        applyFilterAndSort();
                    }
                });
            }
        });
    }

    // ==================== FILTER, SORT & ACTIONS ====================

    private void applyFilterAndSort() {
        if (isShowingGalleryAlbums()) {
            renderGalleryAlbums();
            return;
        }
        shownItems.clear();
        boolean filterMediaHere = (SEC_GALLERY.equals(currentSection)
                && activeGalleryAlbum != null
                && !"__all_media__".equals(activeGalleryAlbum.path)
                && !"__all_videos__".equals(activeGalleryAlbum.path))
                || SEC_DOWNLOADS.equals(currentSection)
                || SEC_FILES.equals(currentSection)
                || SEC_PC_FILES.equals(currentSection);
        for (TalqaHubData.FileItem it : rawItems) {
            if (filterMediaHere && !"all".equals(subFilter)) {
                if (it.isDir) continue;
                if ("photos".equals(subFilter) && !it.isImage) continue;
                if ("videos".equals(subFilter) && !it.isVideo) continue;
            }
            if (!searchQuery.isEmpty() && !it.name.toLowerCase(Locale.US).contains(searchQuery)) continue;
            shownItems.add(it);
        }
        Collections.sort(shownItems, new Comparator<TalqaHubData.FileItem>() {
            @Override public int compare(TalqaHubData.FileItem a, TalqaHubData.FileItem b) {
                if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
                if (sortMode == SORT_NEWEST) return Long.compare(b.mtime, a.mtime);
                if (sortMode == SORT_OLDEST) return Long.compare(a.mtime, b.mtime);
                if (sortMode == SORT_LARGEST) return Long.compare(b.size, a.size);
                if (sortMode == SORT_NAME_DESC) return b.name.compareToIgnoreCase(a.name);
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        rebuildDisplayRows();
        itemAdapter.notifyDataSetChanged();
        if (shownItems.isEmpty()) {
            expEmptyTxt.setText(t("Empty folder", "\u0644\u0627 \u062a\u0648\u062c\u062f \u0645\u0644\u0641\u0627\u062a"));
            expEmptyTxt.setVisibility(View.VISIBLE);
        } else {
            expEmptyTxt.setVisibility(View.GONE);
        }
    }

    private interface PopoverPick { void onPick(int id); }

    private void showAnchoredPopoverMenu(View anchor, String[] labels, String[] icons, final int[] ids, int activeId, final PopoverPick onPick) {
        if (anchor == null) return;
        try { anchor.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
        final Dialog popDlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        Window pw = popDlg.getWindow();
        if (pw != null) {
            pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            pw.setWindowAnimations(0);
            if (Build.VERSION.SDK_INT >= 21) {
                pw.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                pw.setStatusBarColor(Color.TRANSPARENT);
                pw.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        }
        int[] aLoc = new int[2];
        anchor.getLocationOnScreen(aLoc);
        int aW = anchor.getWidth();
        int aH = anchor.getHeight();
        int scrW = getResources().getDisplayMetrics().widthPixels;
        int cardW = dp(208);

        final FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.parseColor("#55000000"));
        backdrop.setAlpha(0f);

        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(6), dp(6), dp(6), dp(6));
        card.setBackground(TalqaTheme.strokeCard(this,
                pal.dark ? Color.parseColor("#F5121318") : pal.dialogBg, pal.line, 18));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setElevation(dp(18));
            card.setClipToOutline(true);
        }
        card.setClickable(true);

        final boolean[] closing = new boolean[]{ false };
        final Runnable dismissPop = new Runnable() {
            @Override public void run() {
                if (closing[0]) return;
                closing[0] = true;
                backdrop.animate().alpha(0f).setDuration(130).start();
                card.animate().scaleX(0.86f).scaleY(0.86f).alpha(0f).translationY(-dp(6))
                        .setDuration(130).withEndAction(new Runnable() {
                            @Override public void run() {
                                try { popDlg.dismiss(); } catch (Exception ignored) {}
                            }
                        }).start();
            }
        };
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismissPop.run(); }
        });

        for (int i = 0; i < labels.length; i++) {
            final int id = ids[i];
            boolean act = (id == activeId);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11), dp(10), dp(11), dp(10));
            row.setBackground(act
                    ? TalqaTheme.calmActivePill(this, pal, 11)
                    : TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 11), pal.ripple));
            if (icons != null && i < icons.length && icons[i] != null) {
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(TalqaTheme.icon(this, icons[i], 15, act ? pal.accentText : pal.textSoft));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(16), dp(16));
                ilp.setMarginEnd(dp(10));
                row.addView(iv, ilp);
            }
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextColor(act ? pal.textStrong : pal.text);
            tv.setTextSize(13f);
            tv.setTypeface(Typeface.create("sans-serif-medium", act ? Typeface.BOLD : Typeface.NORMAL));
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (act) {
                ImageView chk = new ImageView(this);
                chk.setImageDrawable(TalqaTheme.icon(this, "check", 15, pal.accentText));
                row.addView(chk, new LinearLayout.LayoutParams(dp(15), dp(15)));
            }
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (closing[0]) return;
                    closing[0] = true;
                    backdrop.animate().alpha(0f).setDuration(120).start();
                    card.animate().scaleX(0.88f).scaleY(0.88f).alpha(0f).setDuration(120).withEndAction(new Runnable() {
                        @Override public void run() {
                            try { popDlg.dismiss(); } catch (Exception ignored) {}
                            if (onPick != null) onPick.onPick(id);
                        }
                    }).start();
                }
            });
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rlp.topMargin = dp(2);
            card.addView(row, rlp);
        }

        int leftMargin = Math.max(dp(10), Math.min(scrW - cardW - dp(10), aLoc[0] + aW - cardW));
        int topMargin = aLoc[1] + aH + dp(6);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        clp.leftMargin = leftMargin;
        clp.topMargin = topMargin;
        backdrop.addView(card, clp);

        card.setPivotX(cardW - dp(16));
        card.setPivotY(0f);
        card.setAlpha(0f);
        card.setScaleX(0.85f);
        card.setScaleY(0.85f);
        card.setTranslationY(-dp(8));

        popDlg.setContentView(backdrop);
        popDlg.show();
        backdrop.animate().alpha(1f).setDuration(150).start();
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(180)
                .setInterpolator(new android.view.animation.OvershootInterpolator(0.95f))
                .start();
    }

    private void showSortPopover(View anchor) {
        String[] labels = new String[]{
                t("Newest First", "\u0627\u0644\u0623\u062d\u062f\u062b \u0623\u0648\u0644\u0627\u064b"),
                t("Oldest First", "\u0627\u0644\u0623\u0642\u062f\u0645 \u0623\u0648\u0644\u0627\u064b"),
                t("Name (A\u2013Z)", "\u0627\u0644\u0627\u0633\u0645 (A\u2013Z)"),
                t("Name (Z\u2013A)", "\u0627\u0644\u0627\u0633\u0645 (Z\u2013A)"),
                t("Largest First", "\u0627\u0644\u0623\u0643\u0628\u0631 \u062d\u062c\u0645\u0627\u064b")
        };
        int[] ids = new int[]{ SORT_NEWEST, SORT_OLDEST, SORT_NAME, SORT_NAME_DESC, SORT_LARGEST };
        showAnchoredPopoverMenu(anchor, labels, null, ids, sortMode, new PopoverPick() {
            @Override public void onPick(int id) {
                sortMode = id;
                saveCurrentSortMode();
                applyFilterAndSort();
            }
        });
    }

    private void showViewModePopover(View anchor) {
        String[] labels = new String[]{
                t("List", "\u0642\u0627\u0626\u0645\u0629"),
                t("Compact Grid", "\u0634\u0628\u0643\u0629 \u0635\u063a\u064a\u0631\u0629"),
                t("Medium Grid", "\u0634\u0628\u0643\u0629 \u0645\u062a\u0648\u0633\u0637\u0629"),
                t("Large Gallery", "\u0639\u0631\u0636 \u0643\u0628\u064a\u0631")
        };
        String[] icons = new String[]{ "list", "grid_compact", "grid", "grid_large" };
        int[] ids = new int[]{ VIEW_LIST, VIEW_COMPACT, VIEW_GRID, VIEW_LARGE };
        showAnchoredPopoverMenu(anchor, labels, icons, ids, viewMode, new PopoverPick() {
            @Override public void onPick(int id) {
                viewMode = id;
                saveCurrentViewMode();
                applyViewMode();
            }
        });
    }

    private void promptNewFolder() {
        final EditText input = new EditText(this);
        input.setHint(t("Folder name...", "\u0627\u0633\u0645 \u0627\u0644\u0645\u062c\u0644\u062f..."));
        TalqaTheme.dialog(this)
                .setTitle(t("New Folder", "\u0645\u062c\u0644\u062f \u062c\u062f\u064a\u062f"))
                .setView(input)
                .setPositiveButton(t("Create", "\u0625\u0646\u0634\u0627\u0621"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final String nm = input.getText().toString().trim();
                        if (nm.isEmpty()) return;
                        if (SEC_PC_FILES.equals(currentSection)) {
                            ioExec.execute(new Runnable() {
                                @Override public void run() {
                                    try {
                                        org.json.JSONObject j = new org.json.JSONObject();
                                        j.put("dir", currentPcDir);
                                        j.put("name", nm);
                                        final boolean ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-files/mkdir", j.toString());
                                        mainHandler.post(new Runnable() {
                                            @Override public void run() {
                                                if (ok) openPcDir(currentPcDir);
                                                else Toast.makeText(TalqaHubActivity.this, t("Failed", "\u0641\u0634\u0644 \u0627\u0644\u0625\u0646\u0634\u0627\u0621"), Toast.LENGTH_SHORT).show();
                                            }
                                        });
                                    } catch (Exception ignored) {}
                                }
                            });
                        } else if (currentLocalDir != null) {
                            File nf = new File(currentLocalDir, nm);
                            if (nf.mkdirs()) openLocalDir(currentLocalDir);
                        }
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                .show();
    }

    private void pickFileToUploadToPc() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, t("Select file to upload to PC", "\u0627\u062e\u062a\u0631 \u0645\u0644\u0641 \u0644\u0631\u0641\u0639\u0647 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631")), REQ_PICK_UPLOAD);
        } catch (Exception e) {
            Toast.makeText(this, t("No file picker found", "\u0644\u0627 \u064a\u0648\u062c\u062f \u0645\u062a\u0635\u0641\u062d \u0645\u0644\u0641\u0627\u062a"), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_UPLOAD && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final String targetDir = currentPcDir;
            Toast.makeText(this, t("Uploading to PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0631\u0641\u0639 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
            ioExec.execute(new Runnable() {
                @Override public void run() {
                    String name = "upload_" + System.currentTimeMillis();
                    Cursor c = null;
                    try {
                        c = getContentResolver().query(uri, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null);
                        if (c != null && c.moveToFirst()) {
                            String n = c.getString(0);
                            if (n != null && !n.isEmpty()) name = n;
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (c != null) try { c.close(); } catch (Exception ignored) {}
                    }
                    boolean ok = false;
                    File tmpPick = null;
                    try {
                        InputStream is = getContentResolver().openInputStream(uri);
                        if (is != null) {
                            String safeExt = "";
                            int dot = name.lastIndexOf('.');
                            if (dot >= 0 && dot < name.length() - 1) safeExt = name.substring(dot);
                            tmpPick = new File(getCacheDir(), "pick_" + System.currentTimeMillis() + safeExt);
                            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmpPick);
                            try {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                                fos.flush();
                            } finally {
                                try { fos.close(); } catch (Exception ignored) {}
                                try { is.close(); } catch (Exception ignored) {}
                            }
                            ok = TalqaHubData.uploadFileToPc(TalqaHubActivity.this, tmpPick, name, targetDir);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (tmpPick != null) try { tmpPick.delete(); } catch (Exception ignored) {}
                    }
                    final boolean done = ok;
                    final String fn = name;
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(TalqaHubActivity.this,
                                    done ? (t("Uploaded to PC ✓: ", "\u062a\u0645 \u0627\u0644\u0631\u0641\u0639 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713: ") + fn)
                                            : t("Upload failed", "\u0641\u0634\u0644 \u0627\u0644\u0631\u0641\u0639"),
                                    Toast.LENGTH_SHORT).show();
                            if (done && SEC_PC_FILES.equals(currentSection)) openPcDir(targetDir);
                        }
                    });
                }
            });
        } else if (requestCode == REQ_WEB_LOGIN_QR && resultCode == RESULT_OK && data != null) {
            final String qr = data.getStringExtra("qr");
            if (qr != null && qr.startsWith("talqa://weblogin/")) {
                String rest = qr.substring("talqa://weblogin/".length());
                String[] parts = rest.split("/", 2);
                if (parts.length == 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
                    final String sessId = parts[0].trim();
                    final String keyB64 = parts[1].trim();
                    new AlertDialog.Builder(this)
                            .setTitle(t("Open PC on Laptop?", "\u0641\u062a\u062d \u0643\u0645\u0628\u064a\u0648\u062a\u0631\u0643 \u0639\u0644\u0649 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628\u061f"))
                            .setMessage(t("Allow this browser session to view and control your PC screen until you end it.", "\u0627\u0644\u0633\u0645\u0627\u062d \u0644\u0647\u0630\u0647 \u0627\u0644\u062c\u0644\u0633\u0629 \u0628\u0639\u0631\u0636 \u0648\u0627\u0644\u062a\u062d\u0643\u0645 \u0641\u064a \u0634\u0627\u0634\u0629 \u0643\u0645\u0628\u064a\u0648\u062a\u0631\u0643 \u062d\u062a\u0649 \u062a\u0641\u0635\u0644\u0647\u0627."))
                            .setPositiveButton(t("Allow", "\u0645\u0648\u0627\u0641\u0642"), new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface d, int w) {
                                    authorizeWebLoginSessionAsync(sessId, keyB64);
                                }
                            })
                            .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                            .show();
                }
            }
        }
    }

    private void authorizeWebLoginSessionAsync(final String sessId, final String keyB64) {
        Toast.makeText(this, t("Opening PC on laptop...", "\u062c\u0627\u0631\u064a \u0641\u062a\u062d \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0639\u0644\u0649 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                String err = null;
                String createdId = "";
                try {
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String baseUrl = TalqaLinkManager.getActivePcBaseUrl(TalqaHubActivity.this);
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    String token = prefs.getString("token", "");
                    if (baseUrl.isEmpty() || token.isEmpty()) throw new Exception(t("PC not connected", "\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u063a\u064a\u0631 \u0645\u062a\u0635\u0644"));
                    RemoteRendezvous.HttpResp rr = RemoteRendezvous.httpRequestWithDnsFallback(
                            "POST", baseUrl + "/api/web-session/create", edgeIp, token, "application/json", "{}".getBytes(StandardCharsets.UTF_8), 6000, 6000);
                    if (rr == null || rr.code != 200 || rr.body == null) throw new Exception(t("PC did not respond", "\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0644\u0645 \u064a\u0633\u062a\u062c\u0628"));
                    JSONObject res = new JSONObject(new String(rr.body, StandardCharsets.UTF_8));
                    if (!res.optBoolean("ok", false)) throw new Exception(res.optString("error", "Create failed"));
                    createdId = res.optString("id", "");
                    String webTok = res.optString("webToken", "");
                    String remoteUrl = res.optString("remoteUrl", "");
                    String pcName = res.optString("pcName", "PC");
                    if (remoteUrl.isEmpty() && baseUrl.startsWith("https://")) remoteUrl = baseUrl;
                    if (remoteUrl.isEmpty() || webTok.isEmpty()) throw new Exception(t("Cloud tunnel not ready yet", "\u0627\u0644\u0646\u0641\u0642 \u0627\u0644\u0633\u062d\u0627\u0628\u064a \u063a\u064a\u0631 \u062c\u0627\u0647\u0632 \u0628\u0639\u062f"));

                    byte[] keyBytes = android.util.Base64.decode(keyB64, android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
                    byte[] iv = new byte[12];
                    new java.security.SecureRandom().nextBytes(iv);
                    JSONObject pay = new JSONObject();
                    pay.put("url", remoteUrl);
                    pay.put("webToken", webTok);
                    pay.put("pcName", pcName);
                    pay.put("ts", System.currentTimeMillis());
                    javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
                            new javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                            new javax.crypto.spec.GCMParameterSpec(128, iv));
                    byte[] ct = cipher.doFinal(pay.toString().getBytes(StandardCharsets.UTF_8));
                    byte[] full = new byte[iv.length + ct.length];
                    System.arraycopy(iv, 0, full, 0, iv.length);
                    System.arraycopy(ct, 0, full, iv.length, ct.length);
                    byte[] encBytes = android.util.Base64.encodeToString(full, android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP).getBytes(StandardCharsets.UTF_8);

                    String topic = "tq_wl_" + sessId;
                    RemoteRendezvous.postWithDnsFallback("https://ntfy.sh/" + topic, "", "", "text/plain", encBytes, 6000);
                    RemoteRendezvous.postWithDnsFallback("https://textdb.dev/api/data/" + topic, "", "", "text/plain", encBytes, 6000);
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String finalErr = err;
                final String finalId = createdId;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!isAlive()) return;
                        if (finalErr == null) {
                            activeWebSessionId = finalId;
                            if (activeWebSessionBanner != null) activeWebSessionBanner.setVisibility(View.VISIBLE);
                            Toast.makeText(TalqaHubActivity.this, t("PC opened on laptop! ✓", "\u062a\u0645 \u0641\u062a\u062d \u0643\u0645\u0628\u064a\u0648\u062a\u0631\u0643 \u0639\u0644\u0649 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628! \u2713"), Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(TalqaHubActivity.this, finalErr, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        });
    }

    private void revokeActiveWebSessionsAsync() {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String baseUrl = TalqaLinkManager.getActivePcBaseUrl(TalqaHubActivity.this);
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    String token = prefs.getString("token", "");
                    if (!baseUrl.isEmpty() && !token.isEmpty()) {
                        RemoteRendezvous.httpRequestWithDnsFallback(
                                "POST", baseUrl + "/api/web-session/revoke", edgeIp, token, "application/json", "{\"all\":true}".getBytes(StandardCharsets.UTF_8), 5000, 5000);
                    }
                } catch (Exception ignored) {}
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        activeWebSessionId = "";
                        if (activeWebSessionBanner != null) activeWebSessionBanner.setVisibility(View.GONE);
                        Toast.makeText(TalqaHubActivity.this, t("Laptop session ended", "\u062a\u0645 \u0641\u0635\u0644 \u062c\u0644\u0633\u0629 \u0627\u0644\u0644\u0627\u0628\u062a\u0648\u0628"), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void showItemActionDialog(final TalqaHubData.FileItem it) {
        if (it.isDir) {
            if (it.isPc) openPcDir(it.path);
            else openLocalDir(new File(it.path));
            return;
        }
        if (it.pkgName != null && !it.pkgName.isEmpty()) {
            showPcActionSheet(it);
            return;
        }
        showMediaLightbox(it);
    }

    private void showPcActionSheet(final TalqaHubData.FileItem it) {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        if (activeDialog != null) {
            try { activeDialog.dismiss(); } catch (Exception ignored) {}
        }
        if (activeSheetDialog != null) {
            try { activeSheetDialog.dismiss(); } catch (Exception ignored) {}
        }
        activeSheetDialog = dlg;

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#8C000000"));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });

        int sheetW = Math.min(dp(340), Math.round(getResources().getDisplayMetrics().widthPixels * 0.88f));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(TalqaTheme.strokeCard(this, pal.dialogBg, pal.line, 20));
        if (Build.VERSION.SDK_INT >= 21) card.setElevation(dp(18));
        card.setClickable(true);

        // Header: icon/thumb + file name + size/date
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(14), dp(16), dp(13));

        FrameLayout icoBox = new FrameLayout(this);
        ImageView icoIv = new ImageView(this);
        if (it.isImage || it.isVideo) {
            icoBox.setBackground(TalqaTheme.card(this, pal.thumbBg, 10));
            if (Build.VERSION.SDK_INT >= 21) icoBox.setClipToOutline(true);
            bindThumbAsync(icoIv, it, dp(52));
        } else if (it.isDir) {
            icoIv.setScaleType(ImageView.ScaleType.CENTER);
            icoIv.setImageDrawable(MacFileArtDrawable.folderList(this, 30, pal.dark));
        } else if (it.pkgName != null && !it.pkgName.isEmpty()) {
            bindThumbAsync(icoIv, it, dp(52));
        } else {
            icoIv.setScaleType(ImageView.ScaleType.CENTER);
            icoIv.setImageDrawable(MacFileArtDrawable.docList(this, it.name, 32, pal.dark));
        }
        icoBox.addView(icoIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(40), dp(40));
        ilp.setMarginEnd(dp(12));
        head.addView(icoBox, ilp);

        LinearLayout hCol = new LinearLayout(this);
        hCol.setOrientation(LinearLayout.VERTICAL);
        TextView hName = new TextView(this);
        hName.setText(it.name);
        hName.setTextColor(pal.textStrong);
        hName.setTextSize(14f);
        hName.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        hName.setSingleLine(true);
        hName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        hCol.addView(hName);

        TextView hMeta = new TextView(this);
        String metaDt = TalqaHubData.fmtDateTime(it.mtime, isAr(), false);
        String metaTxt = (it.pkgName != null && !it.pkgName.isEmpty())
                ? (it.appVersion + " \u00b7 " + TalqaHubData.fmtBytes(it.size) + (metaDt.isEmpty() ? "" : (" \u00b7 " + metaDt)))
                : (it.isDir
                    ? (formatFolderCount(it) + (metaDt.isEmpty() ? "" : (" \u00b7 " + metaDt)))
                    : (TalqaHubData.fmtBytes(it.size) + (metaDt.isEmpty() ? "" : (" \u00b7 " + metaDt))));
        hMeta.setText(metaTxt);
        hMeta.setTextColor(pal.muted);
        hMeta.setTextSize(11.5f);
        hMeta.setSingleLine(true);
        hCol.addView(hMeta);
        head.addView(hCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);

        View div = new View(this);
        div.setBackgroundColor(pal.line);
        card.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(8), dp(8), dp(8));

        if (it.isPc) {
            if (it.isImage) {
                list.addView(makeSheetActionRow("eye", pal.textStrong, pal.surface2,
                        t("Preview", "\u0645\u0639\u0627\u064a\u0646\u0629"), new View.OnClickListener() {
                            @Override public void onClick(View v) { dlg.dismiss(); showMediaLightbox(it); }
                        }));
            }
            list.addView(makeSheetActionRow("download", pal.textStrong, pal.surface2,
                    t("Download to Phone", "\u062a\u062d\u0645\u064a\u0644 \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); downloadPcItem(it); }
                    }));
            list.addView(makeSheetActionRow("display", pal.textStrong, pal.surface2,
                    t("Open on PC", "\u0641\u062a\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); openPcItemOnPc(it); }
                    }));
            list.addView(makeSheetActionRow("trash", pal.danger, pal.dangerBg,
                    t("Delete on PC", "\u062d\u0630\u0641 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); confirmDeletePcItem(it); }
                    }));
        } else if (it.pkgName != null && !it.pkgName.isEmpty()) {
            list.addView(makeSheetActionRow("download", pal.textStrong, pal.surface2,
                    t("Extract APK to Downloads", "\u0627\u0633\u062a\u062e\u0631\u0627\u062c APK \u0644\u0644\u062a\u0646\u0632\u064a\u0644\u0627\u062a"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); extractAppApk(it); }
                    }));
            list.addView(makeSheetActionRow("upload", pal.textStrong, pal.surface2,
                    t("Send APK to PC", "\u0625\u0631\u0633\u0627\u0644 APK \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); sendLocalItemToPc(it, it.name.replaceAll("[^a-zA-Z0-9._-]", "_") + ".apk"); }
                    }));
            list.addView(makeSheetActionRow("arrow_up_right", pal.textStrong, pal.surface2,
                    t("Open App", "\u0641\u062a\u062d \u0627\u0644\u062a\u0637\u0628\u064a\u0642"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dlg.dismiss();
                            Intent li = getPackageManager().getLaunchIntentForPackage(it.pkgName);
                            if (li != null) startActivity(li);
                            else Toast.makeText(TalqaHubActivity.this, t("Cannot launch system app", "\u0644\u0627 \u064a\u0645\u0643\u0646 \u0641\u062a\u062d \u0647\u0630\u0627 \u0627\u0644\u062a\u0637\u0628\u064a\u0642"), Toast.LENGTH_SHORT).show();
                        }
                    }));
            if (!it.isSystemApp) {
                list.addView(makeSheetActionRow("trash", pal.danger, pal.dangerBg,
                        t("Uninstall App", "\u0625\u0644\u063a\u0627\u0621 \u062a\u062b\u0628\u064a\u062a \u0627\u0644\u062a\u0637\u0628\u064a\u0642"), new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                dlg.dismiss();
                                try {
                                    Intent ui = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + it.pkgName));
                                    startActivity(ui);
                                } catch (Exception ignored) {}
                            }
                        }));
            }
        } else if (it.isDir) {
            if (!clipPaths.isEmpty()) {
                list.addView(makeSheetActionRow("download", pal.accentText, pal.accentSoft,
                        "cut".equals(clipMode)
                                ? t("Move Into Folder (" + clipPaths.size() + ")", "\u0646\u0642\u0644 \u062f\u0627\u062e\u0644 \u0627\u0644\u0645\u062c\u0644\u062f (" + clipPaths.size() + ")")
                                : t("Paste Into Folder (" + clipPaths.size() + ")", "\u0644\u0635\u0642 \u062f\u0627\u062e\u0644 \u0627\u0644\u0645\u062c\u0644\u062f (" + clipPaths.size() + ")"),
                        new View.OnClickListener() {
                            @Override public void onClick(View v) { dlg.dismiss(); pasteClipboardInto(new File(it.path)); }
                        }));
            }
            list.addView(makeSheetActionRow("folder", pal.textStrong, pal.surface2,
                    t("Open", "\u0641\u062a\u062d"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); openLocalDir(new File(it.path)); }
                    }));
            list.addView(makeSheetActionRow("copy", pal.textStrong, pal.surface2,
                    t("Copy", "\u0646\u0633\u062e"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dlg.dismiss();
                            clipPaths.clear();
                            clipPaths.add(it.path);
                            clipMode = "copy";
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Copied — open destination folder and tap Paste",
                                    "\u062a\u0645 \u0627\u0644\u0646\u0633\u062e \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0644\u0635\u0642"), Toast.LENGTH_SHORT).show();
                        }
                    }));
            list.addView(makeSheetActionRow("cut", pal.textStrong, pal.surface2,
                    t("Cut", "\u0642\u0635"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dlg.dismiss();
                            clipPaths.clear();
                            clipPaths.add(it.path);
                            clipMode = "cut";
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Cut — open destination folder and tap Move Here",
                                    "\u062a\u0645 \u0627\u0644\u0642\u0635 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0646\u0642\u0644 \u0647\u0646\u0627"), Toast.LENGTH_SHORT).show();
                        }
                    }));
            list.addView(makeSheetActionRow("edit", pal.textStrong, pal.surface2,
                    t("Rename", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0633\u0645\u064a\u0629"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); promptRenameLocalItem(it, null); }
                    }));
            list.addView(makeSheetActionRow("trash", pal.danger, pal.dangerBg,
                    t("Delete", "\u062d\u0630\u0641"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); confirmDeleteLocalItem(it); }
                    }));
        } else {
            if (".apk".equalsIgnoreCase(it.ext)) {
                list.addView(makeSheetActionRow("apps", pal.accentText, pal.accentSoft,
                        t("Install APK", "\u062a\u062b\u0628\u064a\u062a \u0627\u0644\u062a\u0637\u0628\u064a\u0642 (APK)"), new View.OnClickListener() {
                            @Override public void onClick(View v) { dlg.dismiss(); openLocalFile(new File(it.path)); }
                        }));
            }
            if (it.isImage || it.isVideo) {
                list.addView(makeSheetActionRow("eye", pal.textStrong, pal.surface2,
                        t("Preview", "\u0645\u0639\u0627\u064a\u0646\u0629"), new View.OnClickListener() {
                            @Override public void onClick(View v) { dlg.dismiss(); showMediaLightbox(it); }
                        }));
            }
            list.addView(makeSheetActionRow("upload", pal.textStrong, pal.surface2,
                    t("Send to PC", "\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); sendLocalItemToPc(it, it.name); }
                    }));
            list.addView(makeSheetActionRow("share", pal.textStrong, pal.surface2,
                    t("Share", "\u0645\u0634\u0627\u0631\u0643\u0629"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); shareLocalFile(new File(it.path)); }
                    }));
            list.addView(makeSheetActionRow("copy", pal.textStrong, pal.surface2,
                    t("Copy", "\u0646\u0633\u062e"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dlg.dismiss();
                            clipPaths.clear();
                            clipPaths.add(it.path);
                            clipMode = "copy";
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Copied — open destination folder and tap Paste",
                                    "\u062a\u0645 \u0627\u0644\u0646\u0633\u062e \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0644\u0635\u0642"), Toast.LENGTH_SHORT).show();
                        }
                    }));
            list.addView(makeSheetActionRow("cut", pal.textStrong, pal.surface2,
                    t("Cut", "\u0642\u0635"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dlg.dismiss();
                            clipPaths.clear();
                            clipPaths.add(it.path);
                            clipMode = "cut";
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Cut — open destination folder and tap Move Here",
                                    "\u062a\u0645 \u0627\u0644\u0642\u0635 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0646\u0642\u0644 \u0647\u0646\u0627"), Toast.LENGTH_SHORT).show();
                        }
                    }));
            list.addView(makeSheetActionRow("edit", pal.textStrong, pal.surface2,
                    t("Rename", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0633\u0645\u064a\u0629"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); promptRenameLocalItem(it, null); }
                    }));
            if (it.isImage || it.isVideo) {
                list.addView(makeSheetActionRow("bolt", pal.textStrong, pal.surface2,
                        t("Smart Compress", "\u0636\u063a\u0637 \u0630\u0643\u064a"), new View.OnClickListener() {
                            @Override public void onClick(View v) { dlg.dismiss(); compressSingleLocalItem(it); }
                        }));
            }
            list.addView(makeSheetActionRow("arrow_up_right", pal.textStrong, pal.surface2,
                    t("Open With...", "\u0641\u062a\u062d \u0628\u0648\u0627\u0633\u0637\u0629..."), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); openLocalFile(new File(it.path)); }
                    }));
            list.addView(makeSheetActionRow("trash", pal.danger, pal.dangerBg,
                    t("Delete", "\u062d\u0630\u0641"), new View.OnClickListener() {
                        @Override public void onClick(View v) { dlg.dismiss(); confirmDeleteLocalItem(it); }
                    }));
        }

        card.addView(list);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(sheetW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        scrim.addView(card, clp);

        AnimationSet anim = new AnimationSet(true);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.setDuration(160);
        anim.addAnimation(new ScaleAnimation(0.94f, 1f, 0.94f, 1f,
                Animation.RELATIVE_TO_SELF, 0.5f, Animation.RELATIVE_TO_SELF, 0.5f));
        anim.addAnimation(new AlphaAnimation(0f, 1f));
        card.startAnimation(anim);

        dlg.setContentView(scrim);
        dlg.show();
    }

    private LinearLayout makeSheetActionRow(String iconName, int fgColor, int iconBgColor, String label, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(12), dp(9));
        row.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 12), pal.ripple));

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, iconName, 17, fgColor));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(TalqaTheme.card(this, iconBgColor, 10));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(32), dp(32));
        ilp.setMarginEnd(dp(12));
        row.addView(iv, ilp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fgColor);
        tv.setTextSize(14f);
        tv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(l);
        return row;
    }

    private void promptRenameLocalItem(final TalqaHubData.FileItem it, final Runnable onRenamed) {
        final EditText inp = new EditText(this);
        inp.setText(it.name);
        inp.setTextColor(pal.textStrong);
        inp.setSingleLine(true);
        int dot = it.isDir ? -1 : it.name.lastIndexOf('.');
        inp.setSelection(0, dot > 0 ? dot : it.name.length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(10), dp(20), dp(4));
        box.addView(inp);

        showDlg(TalqaTheme.dialog(this)
                .setTitle(t("Rename", "\u0625\u0639\u0627\u062f\u0629 \u062a\u0633\u0645\u064a\u0629"))
                .setView(box)
                .setPositiveButton(t("Save", "\u062d\u0641\u0638"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        final String nextName = inp.getText().toString().trim();
                        if (nextName.isEmpty() || nextName.equals(it.name) || nextName.contains("/") || nextName.contains("\\")) return;
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                File src = new File(it.path);
                                File dst = new File(src.getParentFile(), nextName);
                                final boolean ok = !dst.exists() && src.renameTo(dst);
                                if (ok) {
                                    try {
                                        android.media.MediaScannerConnection.scanFile(getApplicationContext(),
                                                new String[]{ src.getAbsolutePath(), dst.getAbsolutePath() }, null, null);
                                    } catch (Exception ignored) {}
                                }
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (!isAlive()) return;
                                        if (ok) {
                                            String oldPath = it.path;
                                            it.name = nextName;
                                            it.path = dst.getAbsolutePath();
                                            Bitmap cached = thumbCache.get(oldPath);
                                            if (cached != null) thumbCache.put(it.path, cached);
                                            applyFilterAndSort();
                                            if (onRenamed != null) onRenamed.run();
                                            Toast.makeText(TalqaHubActivity.this, t("Renamed ✓", "\u062a\u0645 \u062a\u063a\u064a\u064a\u0631 \u0627\u0644\u0627\u0633\u0645 \u2713"), Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(TalqaHubActivity.this, t("Rename failed", "\u062a\u0639\u0630\u0631 \u062a\u063a\u064a\u064a\u0631 \u0627\u0644\u0627\u0633\u0645"), Toast.LENGTH_SHORT).show();
                                        }
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null));
    }

    private void compressSingleLocalItem(final TalqaHubData.FileItem it) {
        Toast.makeText(this, t("Compressing...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0636\u063a\u0637..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                File f = new File(it.path);
                int mode = SmartMediaCompressor.getStats(TalqaHubActivity.this).qualityMode;
                final long saved = it.isVideo
                        ? SmartMediaCompressor.compressVideoFile(TalqaHubActivity.this, f, mode)
                        : SmartMediaCompressor.compressImageFile(TalqaHubActivity.this, f, mode);
                if (saved > 0) it.size = f.length();
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!isAlive()) return;
                        if (saved > 0) {
                            applyFilterAndSort();
                            Toast.makeText(TalqaHubActivity.this, t("Saved ", "\u062a\u0645 \u062a\u0648\u0641\u064a\u0631 ") + TalqaHubData.fmtBytes(saved) + " ✓", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(TalqaHubActivity.this, t("Already optimal ✓", "\u0627\u0644\u0645\u0644\u0641 \u0645\u0636\u063a\u0648\u0637 \u0628\u0627\u0644\u0641\u0639\u0644 \u2713"), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private void openLocalFile(File f) {
        try {
            Uri uri = ApkFileProvider.getUriForFile(f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, ApkFileProvider.guessMimeType(f.getName()));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, t("No app found to open this file", "\u0644\u0627 \u064a\u0648\u062c\u062f \u062a\u0637\u0628\u064a\u0642 \u0644\u0641\u062a\u062d \u0647\u0630\u0627 \u0627\u0644\u0645\u0644\u0641"), Toast.LENGTH_SHORT).show();
        }
    }

    private void shareLocalFile(File f) {
        try {
            Uri uri = ApkFileProvider.getUriForFile(f);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(ApkFileProvider.guessMimeType(f.getName()));
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, f.getName()));
        } catch (Exception ignored) {}
    }

    private void extractAppApk(final TalqaHubData.FileItem it) {
        Toast.makeText(this, t("Extracting APK...", "\u062c\u0627\u0631\u064a \u0627\u0633\u062a\u062e\u0631\u0627\u062c APK..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                String destName = it.name.replaceAll("[^a-zA-Z0-9._-]", "_") + ".apk";
                try {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TalqaPhone");
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, destName);
                    FileInputStream fis = new FileInputStream(new File(it.path));
                    FileOutputStream fos = new FileOutputStream(out);
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = fis.read(buf)) > 0) fos.write(buf, 0, r);
                    fis.close(); fos.close();
                    ok = true;
                } catch (Exception ignored) {}
                final boolean done = ok;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(TalqaHubActivity.this,
                                done ? (t("Saved to Downloads/TalqaPhone/", "\u062a\u0645 \u0627\u0644\u062d\u0641\u0638 \u0641\u064a Downloads/TalqaPhone/") + destName)
                                        : t("Extract failed", "\u0641\u0634\u0644 \u0627\u0644\u0627\u0633\u062a\u062e\u0631\u0627\u062c"),
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void sendLocalItemToPc(final TalqaHubData.FileItem it, final String uploadName) {
        Toast.makeText(this, t("Sending to PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    ok = TalqaHubData.uploadFileToPc(TalqaHubActivity.this, new File(it.path), uploadName, currentPcDir);
                } catch (Exception ignored) {}
                final boolean done = ok;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!isAlive()) return;
                        Toast.makeText(TalqaHubActivity.this,
                                done ? t("Sent to PC ✓", "\u062a\u0645 \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713") : t("PC unreachable", "\u062a\u0639\u0630\u0631 \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void confirmDeleteLocalItem(final TalqaHubData.FileItem it) {
        showDlg(TalqaTheme.dialog(this)
                .setTitle(t("Delete File?", "\u062d\u0630\u0641 \u0627\u0644\u0645\u0644\u0641\u061f"))
                .setMessage(it.name)
                .setPositiveButton(t("Delete", "\u062d\u0630\u0641"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                final boolean deleted = new File(it.path).delete();
                                if (deleted) {
                                    try {
                                        android.media.MediaScannerConnection.scanFile(getApplicationContext(), new String[]{ it.path }, null, null);
                                    } catch (Exception ignored) {}
                                }
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (!isAlive()) return;
                                        if (deleted) {
                                            rawItems.remove(it);
                                            applyFilterAndSort();
                                            Toast.makeText(TalqaHubActivity.this, t("Deleted ✓", "\u062a\u0645 \u0627\u0644\u062d\u0630\u0641 \u2713"), Toast.LENGTH_SHORT).show();
                                        }
                                    }
                                });
                            }
                        });
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null));
    }

    private Dialog activeSheetDialog = null;

    private static Bitmap decodeLocalPreviewBitmap(String path, int maxDim) {
        if (path == null || path.isEmpty()) return null;
        try {
            int rotDeg = 0;
            try {
                android.media.ExifInterface ex = new android.media.ExifInterface(path);
                int ori = ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL);
                if (ori == android.media.ExifInterface.ORIENTATION_ROTATE_90) rotDeg = 90;
                else if (ori == android.media.ExifInterface.ORIENTATION_ROTATE_180) rotDeg = 180;
                else if (ori == android.media.ExifInterface.ORIENTATION_ROTATE_270) rotDeg = 270;
            } catch (Exception ignored) {}

            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bo);
            if (bo.outWidth <= 0 || bo.outHeight <= 0) return null;
            int sample = 1;
            int longest = Math.max(bo.outWidth, bo.outHeight);
            while (longest / (sample * 2) >= maxDim) sample *= 2;

            Bitmap bmp = null;
            for (int attempt = 0; attempt < 2 && bmp == null; attempt++) {
                try {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample * (attempt == 0 ? 1 : 2);
                    bmp = BitmapFactory.decodeFile(path, opts);
                } catch (OutOfMemoryError oom) {
                    System.gc();
                }
            }
            if (bmp != null && rotDeg != 0) {
                try {
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.postRotate(rotDeg);
                    Bitmap rot = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    if (rot != bmp) { bmp.recycle(); bmp = rot; }
                } catch (Throwable ignored) {}
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static class ZoomableImageView extends ImageView {
        interface Listener {
            void onZoomChanged(float scale);
            void onSingleTap();
            void onSwipeStep(int delta);
        }

        private final android.graphics.Matrix drawMatrix = new android.graphics.Matrix();
        private final float[] mVals = new float[9];
        private final android.view.ScaleGestureDetector scaleDet;
        private final android.view.GestureDetector gestDet;
        private float curScale = 1f;
        private float baseScale = 1f;
        private float swipeRawDownX = 0f, swipeRawDownY = 0f, swipeDragX = 0f;
        private boolean swipeDragging = false;
        private Listener listener;

        ZoomableImageView(android.content.Context ctx, final Listener l) {
            super(ctx);
            this.listener = l;
            setScaleType(ScaleType.MATRIX);
            scaleDet = new android.view.ScaleGestureDetector(ctx, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(android.view.ScaleGestureDetector d) {
                    applyScaleFactor(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                    return true;
                }
            });
            gestDet = new android.view.GestureDetector(ctx, new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(android.view.MotionEvent e) { return true; }
                @Override public boolean onSingleTapConfirmed(android.view.MotionEvent e) {
                    if (listener != null) listener.onSingleTap();
                    return true;
                }
                @Override public boolean onDoubleTap(android.view.MotionEvent e) {
                    if (curScale > 1.25f) resetZoom();
                    else zoomTo(2.5f, e.getX(), e.getY());
                    return true;
                }
                @Override public boolean onScroll(android.view.MotionEvent e1, android.view.MotionEvent e2, float dx, float dy) {
                    if (curScale > 1.04f) {
                        drawMatrix.postTranslate(-dx, -dy);
                        clampTranslation();
                        setImageMatrix(drawMatrix);
                        return true;
                    }
                    return false;
                }
                @Override public boolean onFling(android.view.MotionEvent e1, android.view.MotionEvent e2, float vx, float vy) {
                    if (curScale <= 1.05f && e1 != null && e2 != null) {
                        float dx = e2.getX() - e1.getX();
                        float dy = e2.getY() - e1.getY();
                        if (Math.abs(dx) > 90 && Math.abs(dx) > Math.abs(dy) * 1.4f && Math.abs(vx) > 250) {
                            if (listener != null) listener.onSwipeStep(dx < 0 ? 1 : -1);
                            return true;
                        }
                    }
                    return false;
                }
            });
        }

        @Override public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            post(new Runnable() {
                @Override public void run() { fitToView(); }
            });
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            fitToView();
        }

        void fitToView() {
            Drawable d = getDrawable();
            int vw = getWidth(), vh = getHeight();
            if (d == null || vw <= 0 || vh <= 0) return;
            int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) return;
            baseScale = Math.min((float) vw / dw, (float) vh / dh);
            curScale = 1f;
            drawMatrix.reset();
            drawMatrix.postScale(baseScale, baseScale);
            drawMatrix.postTranslate((vw - dw * baseScale) * 0.5f, (vh - dh * baseScale) * 0.5f);
            setImageMatrix(drawMatrix);
            if (listener != null) listener.onZoomChanged(curScale);
        }

        void resetZoom() { fitToView(); }

        void stepZoom(float delta) {
            zoomTo(curScale + delta, getWidth() * 0.5f, getHeight() * 0.5f);
        }

        void zoomTo(float target, float fx, float fy) {
            float clamped = Math.max(1f, Math.min(5f, target));
            float factor = clamped / Math.max(0.01f, curScale);
            applyScaleFactor(factor, fx, fy);
        }

        private void applyScaleFactor(float factor, float fx, float fy) {
            float next = Math.max(1f, Math.min(5f, curScale * factor));
            float actual = next / Math.max(0.01f, curScale);
            curScale = next;
            drawMatrix.postScale(actual, actual, fx, fy);
            clampTranslation();
            setImageMatrix(drawMatrix);
            if (listener != null) listener.onZoomChanged(curScale);
        }

        private void clampTranslation() {
            Drawable d = getDrawable();
            if (d == null) return;
            int vw = getWidth(), vh = getHeight();
            float contentW = d.getIntrinsicWidth() * baseScale * curScale;
            float contentH = d.getIntrinsicHeight() * baseScale * curScale;
            drawMatrix.getValues(mVals);
            float tx = mVals[android.graphics.Matrix.MTRANS_X];
            float ty = mVals[android.graphics.Matrix.MTRANS_Y];
            float dx = 0f, dy = 0f;
            if (contentW <= vw) dx = (vw - contentW) * 0.5f - tx;
            else if (tx > 0) dx = -tx;
            else if (tx + contentW < vw) dx = (vw - contentW) - tx;
            if (contentH <= vh) dy = (vh - contentH) * 0.5f - ty;
            else if (ty > 0) dy = -ty;
            else if (ty + contentH < vh) dy = (vh - contentH) - ty;
            if (dx != 0f || dy != 0f) drawMatrix.postTranslate(dx, dy);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent ev) {
            boolean s = scaleDet.onTouchEvent(ev);
            if (curScale <= 1.05f && ev.getPointerCount() == 1 && !scaleDet.isInProgress()) {
                int act = ev.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    swipeRawDownX = ev.getRawX();
                    swipeRawDownY = ev.getRawY();
                    swipeDragging = false;
                    swipeDragX = 0f;
                } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                    float dx = ev.getRawX() - swipeRawDownX;
                    float dy = ev.getRawY() - swipeRawDownY;
                    if (!swipeDragging && Math.abs(dx) > 18f && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                        swipeDragging = true;
                    }
                    if (swipeDragging) {
                        swipeDragX = dx;
                        setTranslationX(dx);
                    }
                } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                    if (swipeDragging) {
                        swipeDragging = false;
                        int w = Math.max(1, getWidth());
                        if (act == android.view.MotionEvent.ACTION_UP && Math.abs(swipeDragX) > w * 0.20f) {
                            if (listener != null) listener.onSwipeStep(swipeDragX < 0 ? 1 : -1);
                        } else {
                            animate().translationX(0f).setDuration(190)
                                    .setInterpolator(new DecelerateInterpolator(2f)).start();
                        }
                        return true;
                    }
                }
            } else if (swipeDragging) {
                swipeDragging = false;
                animate().translationX(0f).setDuration(160).start();
            }
            boolean g = gestDet.onTouchEvent(ev);
            return s || g || super.onTouchEvent(ev);
        }
    }

    private ImageView makeLightboxDockBtn(String iconName, int colorInt, View.OnClickListener l) {
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(TalqaTheme.icon(this, iconName, 17, colorInt));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 99), Color.parseColor("#2AFFFFFF")));
        iv.setOnClickListener(l);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        return iv;
    }

    private View makeLightboxDockSepVertical() {
        View sep = new View(this);
        sep.setBackgroundColor(Color.parseColor("#24FFFFFF"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(22), Math.max(1, dp(1)));
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        sep.setLayoutParams(lp);
        return sep;
    }

    private static boolean isTextPreviewExt(String ext) {
        if (ext == null) return false;
        String e = ext.toLowerCase(Locale.US);
        return ".txt".equals(e) || ".json".equals(e) || ".xml".equals(e)
                || ".html".equals(e) || ".htm".equals(e) || ".js".equals(e)
                || ".ts".equals(e) || ".css".equals(e) || ".md".equals(e)
                || ".log".equals(e) || ".csv".equals(e) || ".py".equals(e)
                || ".java".equals(e) || ".kt".equals(e) || ".sql".equals(e)
                || ".ini".equals(e) || ".cfg".equals(e) || ".yml".equals(e)
                || ".yaml".equals(e) || ".sh".equals(e);
    }

    private static String fmtMediaMs(int ms) {
        if (ms <= 0) return "0:00";
        int totalSec = ms / 1000;
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private void showMediaLightbox(final TalqaHubData.FileItem startItem) {
        if (startItem != null && startItem.isImage && !startItem.isPc) {
            ioExec.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap preloaded = decodeLocalPreviewBitmap(startItem.path, 1920);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (isAlive()) openMediaLightboxUi(startItem, preloaded);
                        }
                    });
                }
            });
            return;
        }
        openMediaLightboxUi(startItem, null);
    }

    private void openMediaLightboxUi(final TalqaHubData.FileItem startItem, final Bitmap preloadedBmp) {
        final List<TalqaHubData.FileItem> mediaList = new ArrayList<>();
        for (TalqaHubData.FileItem x : shownItems) {
            if (!x.isDir && (x.pkgName == null || x.pkgName.isEmpty())) mediaList.add(x);
        }
        int startIdx = mediaList.indexOf(startItem);
        if (startIdx < 0) {
            mediaList.clear();
            mediaList.add(startItem);
            startIdx = 0;
        }
        final int[] curIdx = new int[]{ startIdx };
        final java.util.concurrent.atomic.AtomicInteger loadGen = new java.util.concurrent.atomic.AtomicInteger(0);
        final boolean[] chromeVisible = new boolean[]{ true };
        final Runnable[] stopMedia = new Runnable[]{ null };
        final View[] activeVideoCtrl = new View[]{ null };
        final boolean[] videoPlaying = new boolean[]{ false };
        final int[] topInsetPx = new int[]{ dp(14) };
        final int[] botInsetPx = new int[]{ dp(14) };
        final int[] slideDir = new int[]{ 0 };
        final java.util.LinkedHashSet<String> markedPaths = new java.util.LinkedHashSet<>();
        final LruCache<String, Bitmap> previewCache = new LruCache<>(5);
        if (preloadedBmp != null && !preloadedBmp.isRecycled() && startItem != null && startItem.path != null) {
            previewCache.put(startItem.path, preloadedBmp);
        }

        final Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        if (activeDialog != null) {
            try { activeDialog.dismiss(); } catch (Exception ignored) {}
        }
        if (activeSheetDialog != null) {
            try { activeSheetDialog.dismiss(); } catch (Exception ignored) {}
        }
        activeSheetDialog = dlg;
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface dialog) {
                loadGen.incrementAndGet();
                if (stopMedia[0] != null) {
                    try { stopMedia[0].run(); } catch (Exception ignored) {}
                    stopMedia[0] = null;
                }
                try { previewCache.evictAll(); } catch (Exception ignored) {}
                activeVideoCtrl[0] = null;
                videoPlaying[0] = false;
                chromeVisible[0] = true;
            }
        });

        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#FF08080B"));
        TalqaTheme.applyAppFontTree(TalqaHubActivity.this, root);

        final FrameLayout stage = new FrameLayout(this);
        root.addView(stage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle Top Scrim so photo name + date are always crisp over bright photos
        final View topScrim = new View(this);
        GradientDrawable scrimGrad = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{ Color.parseColor("#E608080B"), Color.parseColor("#7A08080B"), Color.parseColor("#0008080B") });
        topScrim.setBackground(scrimGrad);
        root.addView(topScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(120), Gravity.TOP));

        // Cohesive Top Header: Frameless Title + Red Dot Date  |  Sleek 38dp Circular 3-Dots
        final LinearLayout topHeader = new LinearLayout(this);
        topHeader.setOrientation(LinearLayout.HORIZONTAL);
        topHeader.setGravity(Gravity.CENTER_VERTICAL);

        final LinearLayout infoPill = new LinearLayout(this);
        infoPill.setOrientation(LinearLayout.VERTICAL);
        infoPill.setGravity(Gravity.START);

        final TextView infoName = new TextView(this);
        infoName.setTextColor(Color.parseColor("#FAFAFA"));
        infoName.setTextSize(14.5f);
        infoName.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
        infoName.setSingleLine(true);
        infoName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        infoName.setShadowLayer(6f, 0f, 1.5f, Color.parseColor("#CC000000"));
        infoPill.addView(infoName);

        final LinearLayout metaRow = new LinearLayout(this);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = dp(3);

        View metaDot = new View(this);
        metaDot.setBackground(TalqaTheme.card(this, Color.parseColor("#E50914"), 99));
        LinearLayout.LayoutParams mdLp = new LinearLayout.LayoutParams(dp(5), dp(5));
        mdLp.setMarginEnd(dp(6));
        metaRow.addView(metaDot, mdLp);

        final TextView infoMeta = new TextView(this);
        infoMeta.setTextColor(Color.parseColor("#B8B8C6"));
        infoMeta.setTextSize(11.5f);
        infoMeta.setTypeface(TalqaTheme.fontMedium(TalqaHubActivity.this));
        infoMeta.setSingleLine(true);
        infoMeta.setShadowLayer(4f, 0f, 1f, Color.parseColor("#CC000000"));
        metaRow.addView(infoMeta);
        infoPill.addView(metaRow, mrLp);

        LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ipLp.setMarginEnd(dp(12));
        topHeader.addView(infoPill, ipLp);

        final ImageView markBtn = new ImageView(this);
        markBtn.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        mbLp.setMarginEnd(dp(8));
        topHeader.addView(markBtn, mbLp);

        final ImageView dotsBtn = new ImageView(this);
        dotsBtn.setScaleType(ImageView.ScaleType.CENTER);
        topHeader.addView(dotsBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));

        final FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        thLp.topMargin = dp(12);
        thLp.setMarginStart(dp(18));
        thLp.setMarginEnd(dp(16));
        root.addView(topHeader, thLp);

        final ScrollView dockDropWrap = new ScrollView(this);
        dockDropWrap.setVerticalScrollBarEnabled(false);
        dockDropWrap.setBackground(TalqaTheme.card(this, Color.parseColor("#F213141A"), 20));
        if (Build.VERSION.SDK_INT >= 21) dockDropWrap.setElevation(dp(14));
        dockDropWrap.setVisibility(View.GONE);

        final LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.CENTER_HORIZONTAL);
        dock.setPadding(dp(5), dp(8), dp(5), dp(8));
        dockDropWrap.addView(dock);

        final FrameLayout.LayoutParams dkLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        dkLp.topMargin = dp(58);
        dkLp.setMarginEnd(dp(16));
        dkLp.bottomMargin = dp(24);
        root.addView(dockDropWrap, dkLp);

        final LinearLayout markDeckWrap = new LinearLayout(this);
        markDeckWrap.setOrientation(LinearLayout.HORIZONTAL);
        markDeckWrap.setGravity(Gravity.CENTER_VERTICAL);
        markDeckWrap.setPadding(dp(12), dp(9), dp(10), dp(9));
        markDeckWrap.setBackground(TalqaTheme.strokeCard(this, Color.parseColor("#EB13141A"), Color.parseColor("#38FFFFFF"), 26));
        if (Build.VERSION.SDK_INT >= 21) markDeckWrap.setElevation(dp(16));
        markDeckWrap.setVisibility(View.GONE);
        final FrameLayout.LayoutParams mdWrapLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        mdWrapLp.bottomMargin = dp(20);
        root.addView(markDeckWrap, mdWrapLp);

        final Runnable[] renderCurrent = new Runnable[1];
        final Runnable[] syncMarkBtnStyle = new Runnable[1];
        final Runnable[] syncMarkDeck = new Runnable[1];

        final Runnable syncDotsStyle = new Runnable() {
            @Override public void run() {
                boolean open = dockDropWrap.getVisibility() == View.VISIBLE;
                dotsBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "dots", 18,
                        Color.parseColor(open ? "#FF1F26" : "#FAFAFA")));
                dotsBtn.setBackground(TalqaTheme.ripple(
                        TalqaTheme.card(TalqaHubActivity.this, Color.parseColor(open ? "#33E50914" : "#B316171F"), 99),
                        Color.parseColor("#24FFFFFF")));
            }
        };
        syncDotsStyle.run();

        final Runnable[] scheduleVideoAutoHide = new Runnable[1];
        final Runnable autoHideTask = new Runnable() {
            @Override public void run() {
                if (!dlg.isShowing() || !videoPlaying[0] || dockDropWrap.getVisibility() == View.VISIBLE) return;
                chromeVisible[0] = false;
                topScrim.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) topScrim.setVisibility(View.INVISIBLE); }
                }).start();
                topHeader.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) topHeader.setVisibility(View.INVISIBLE); }
                }).start();
                if (activeVideoCtrl[0] != null) {
                    final View vc = activeVideoCtrl[0];
                    vc.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                        @Override public void run() { if (!chromeVisible[0]) vc.setVisibility(View.INVISIBLE); }
                    }).start();
                }
                if (markDeckWrap.getVisibility() == View.VISIBLE) {
                    markDeckWrap.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
                        @Override public void run() { if (!chromeVisible[0] && !markedPaths.isEmpty()) markDeckWrap.setVisibility(View.INVISIBLE); }
                    }).start();
                }
            }
        };
        scheduleVideoAutoHide[0] = new Runnable() {
            @Override public void run() {
                mainHandler.removeCallbacks(autoHideTask);
                if (videoPlaying[0] && dockDropWrap.getVisibility() != View.VISIBLE) {
                    mainHandler.postDelayed(autoHideTask, 2800L);
                }
            }
        };

        final Runnable setChrome = new Runnable() {
            @Override public void run() {
                float a = chromeVisible[0] ? 1f : 0f;
                if (chromeVisible[0]) {
                    topScrim.setVisibility(View.VISIBLE);
                    topHeader.setVisibility(View.VISIBLE);
                    if (activeVideoCtrl[0] != null) activeVideoCtrl[0].setVisibility(View.VISIBLE);
                    if (!markedPaths.isEmpty()) markDeckWrap.setVisibility(View.VISIBLE);
                }
                topScrim.animate().alpha(a).setDuration(170).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) topScrim.setVisibility(View.INVISIBLE); }
                }).start();
                topHeader.animate().alpha(a).setDuration(170).withEndAction(new Runnable() {
                    @Override public void run() { if (!chromeVisible[0]) topHeader.setVisibility(View.INVISIBLE); }
                }).start();
                if (activeVideoCtrl[0] != null) {
                    final View vc = activeVideoCtrl[0];
                    vc.animate().alpha(a).setDuration(170).withEndAction(new Runnable() {
                        @Override public void run() { if (!chromeVisible[0]) vc.setVisibility(View.INVISIBLE); }
                    }).start();
                }
                if (!markedPaths.isEmpty()) {
                    markDeckWrap.animate().alpha(a).setDuration(170).withEndAction(new Runnable() {
                        @Override public void run() { if (!chromeVisible[0] && !markedPaths.isEmpty()) markDeckWrap.setVisibility(View.INVISIBLE); }
                    }).start();
                }
                if (!chromeVisible[0]) {
                    dockDropWrap.setVisibility(View.GONE);
                    syncDotsStyle.run();
                    mainHandler.removeCallbacks(autoHideTask);
                } else {
                    scheduleVideoAutoHide[0].run();
                }
            }
        };

        final Runnable toggleChrome = new Runnable() {
            @Override public void run() {
                if (dockDropWrap.getVisibility() == View.VISIBLE) {
                    dockDropWrap.setVisibility(View.GONE);
                    syncDotsStyle.run();
                    scheduleVideoAutoHide[0].run();
                    return;
                }
                chromeVisible[0] = !chromeVisible[0];
                setChrome.run();
            }
        };

        dotsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean opening = dockDropWrap.getVisibility() != View.VISIBLE;
                if (opening) {
                    mainHandler.removeCallbacks(autoHideTask);
                    dockDropWrap.setVisibility(View.VISIBLE);
                    syncDotsStyle.run();
                    dockDropWrap.setPivotX(dockDropWrap.getWidth() > 0 ? dockDropWrap.getWidth() : dp(48));
                    dockDropWrap.setPivotY(0f);
                    dockDropWrap.setAlpha(0f);
                    dockDropWrap.setScaleX(0.85f);
                    dockDropWrap.setScaleY(0.85f);
                    dockDropWrap.setTranslationY(-dp(8));
                    dockDropWrap.animate()
                            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                            .setDuration(180)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(1.05f))
                            .start();
                } else {
                    dockDropWrap.setVisibility(View.GONE);
                    syncDotsStyle.run();
                    scheduleVideoAutoHide[0].run();
                }
            }
        });

        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    topInsetPx[0] = insets.getSystemWindowInsetTop();
                    botInsetPx[0] = insets.getSystemWindowInsetBottom();
                    thLp.topMargin = dp(12) + topInsetPx[0];
                    topHeader.setLayoutParams(thLp);
                    dkLp.topMargin = dp(58) + topInsetPx[0];
                    dockDropWrap.setLayoutParams(dkLp);
                    if (activeVideoCtrl[0] != null) {
                        FrameLayout.LayoutParams vclp = (FrameLayout.LayoutParams) activeVideoCtrl[0].getLayoutParams();
                        vclp.bottomMargin = dp(18) + botInsetPx[0];
                        activeVideoCtrl[0].setLayoutParams(vclp);
                    }
                    mdWrapLp.bottomMargin = dp(18) + botInsetPx[0] + (activeVideoCtrl[0] != null ? dp(88) : 0);
                    markDeckWrap.setLayoutParams(mdWrapLp);
                    return insets;
                }
            });
        }

        syncMarkBtnStyle[0] = new Runnable() {
            @Override public void run() {
                if (mediaList.isEmpty()) return;
                int idx = Math.max(0, Math.min(curIdx[0], mediaList.size() - 1));
                String p = mediaList.get(idx).path;
                boolean marked = p != null && markedPaths.contains(p);
                markBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, marked ? "check" : "select_all", 17,
                        Color.parseColor(marked ? "#FF1F26" : "#FAFAFA")));
                markBtn.setBackground(TalqaTheme.ripple(
                        marked
                                ? TalqaTheme.strokeCard(TalqaHubActivity.this, Color.parseColor("#38E50914"), Color.parseColor("#CCFF1F26"), 99)
                                : TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#B316171F"), 99),
                        Color.parseColor("#24FFFFFF")));
            }
        };

        markBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mediaList.isEmpty()) return;
                int idx = Math.max(0, Math.min(curIdx[0], mediaList.size() - 1));
                String p = mediaList.get(idx).path;
                if (p == null) return;
                if (markedPaths.contains(p)) markedPaths.remove(p);
                else markedPaths.add(p);
                try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
                markBtn.setScaleX(0.88f);
                markBtn.setScaleY(0.88f);
                markBtn.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                syncMarkBtnStyle[0].run();
                syncMarkDeck[0].run();
                scheduleVideoAutoHide[0].run();
            }
        });

        final Runnable runShareMarked = new Runnable() {
            @Override public void run() {
                ArrayList<Uri> uris = new ArrayList<>();
                for (String p : markedPaths) {
                    for (TalqaHubData.FileItem it : mediaList) {
                        if (p.equals(it.path) && !it.isPc) {
                            try { uris.add(ApkFileProvider.getUriForFile(new File(it.path))); } catch (Exception ignored) {}
                            break;
                        }
                    }
                }
                if (uris.isEmpty()) return;
                try {
                    Intent i;
                    if (uris.size() == 1) {
                        i = new Intent(Intent.ACTION_SEND);
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                    } else {
                        i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                        i.setType("*/*");
                        i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                    }
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, t("Share", "\u0645\u0634\u0627\u0631\u0643\u0629")));
                } catch (Exception ignored) {}
            }
        };

        final Runnable runUploadMarked = new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> targets = new ArrayList<>();
                for (String p : markedPaths) {
                    for (TalqaHubData.FileItem it : mediaList) {
                        if (p.equals(it.path) && !it.isPc) { targets.add(it); break; }
                    }
                }
                if (targets.isEmpty()) return;
                Toast.makeText(TalqaHubActivity.this, t("Sending to PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u0631\u0633\u0627\u0644 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
                ioExec.execute(new Runnable() {
                    @Override public void run() {
                        int ok = 0;
                        for (TalqaHubData.FileItem it : targets) {
                            if (TalqaHubData.uploadFileToPc(TalqaHubActivity.this, new File(it.path), it.name, currentPcDir)) ok++;
                        }
                        final int doneCnt = ok;
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (!isAlive()) return;
                                if (doneCnt > 0) {
                                    markedPaths.clear();
                                    syncMarkBtnStyle[0].run();
                                    syncMarkDeck[0].run();
                                }
                                Toast.makeText(TalqaHubActivity.this,
                                        doneCnt > 0 ? t("Sent " + doneCnt + " file(s) to PC \u2713", "\u062a\u0645 \u0625\u0631\u0633\u0627\u0644 " + doneCnt + " \u0645\u0644\u0641 \u0644\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713")
                                                : t("Transfer failed", "\u0641\u0634\u0644 \u0627\u0644\u0646\u0642\u0644"),
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                });
            }
        };

        final Runnable runDownloadMarked = new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> targets = new ArrayList<>();
                for (String p : markedPaths) {
                    for (TalqaHubData.FileItem it : mediaList) {
                        if (p.equals(it.path) && it.isPc) { targets.add(it); break; }
                    }
                }
                if (targets.isEmpty()) return;
                Toast.makeText(TalqaHubActivity.this, t("Downloading from PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u0645\u064a\u0644 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
                ioExec.execute(new Runnable() {
                    @Override public void run() {
                        int ok = 0;
                        for (TalqaHubData.FileItem it : targets) {
                            if (TalqaHubData.downloadPcFile(TalqaHubActivity.this, it.path, it.name) != null) ok++;
                        }
                        final int doneCnt = ok;
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (!isAlive()) return;
                                if (doneCnt > 0) {
                                    markedPaths.clear();
                                    syncMarkBtnStyle[0].run();
                                    syncMarkDeck[0].run();
                                }
                                Toast.makeText(TalqaHubActivity.this,
                                        doneCnt > 0 ? t("Saved " + doneCnt + " file(s) to Downloads/TalqaPhone \u2713",
                                                        "\u062a\u0645 \u062d\u0641\u0638 " + doneCnt + " \u0645\u0644\u0641 \u0641\u064a Downloads/TalqaPhone \u2713")
                                                : t("Download failed", "\u0641\u0634\u0644 \u0627\u0644\u062a\u062d\u0645\u064a\u0644"),
                                        Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                });
            }
        };

        final Runnable runDeleteMarkedOrCurrent = new Runnable() {
            @Override public void run() {
                final List<TalqaHubData.FileItem> targets = new ArrayList<>();
                if (!markedPaths.isEmpty()) {
                    for (String p : markedPaths) {
                        for (TalqaHubData.FileItem it : mediaList) {
                            if (p.equals(it.path)) { targets.add(it); break; }
                        }
                    }
                } else if (!mediaList.isEmpty()) {
                    int idx = Math.max(0, Math.min(curIdx[0], mediaList.size() - 1));
                    targets.add(mediaList.get(idx));
                }
                if (targets.isEmpty()) return;
                final boolean onPc = targets.get(0).isPc;
                String title = onPc
                        ? t("Delete " + targets.size() + " item(s) on PC?", "\u062d\u0630\u0641 " + targets.size() + " \u0639\u0646\u0635\u0631 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f")
                        : t("Delete " + targets.size() + " item(s)?", "\u062d\u0630\u0641 " + targets.size() + " \u0639\u0646\u0635\u0631\u061f");
                String msg = targets.size() == 1 ? targets.get(0).name : (targets.size() + " " + t("marked items will be permanently deleted.", "\u0639\u0646\u0635\u0631 \u0645\u0639\u0644\u0651\u0645 \u0633\u064a\u062a\u0645 \u062d\u0630\u0641\u0647\u0645 \u0646\u0647\u0627\u0626\u064a\u0627\u064b."));
                TalqaTheme.dialog(TalqaHubActivity.this)
                        .setTitle(title)
                        .setMessage(msg)
                        .setPositiveButton(t("Delete", "\u062d\u0630\u0641"), new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                ioExec.execute(new Runnable() {
                                    @Override public void run() {
                                        final List<TalqaHubData.FileItem> removed = new ArrayList<>();
                                        List<String> scanPaths = new ArrayList<>();
                                        for (TalqaHubData.FileItem it : targets) {
                                            boolean ok = false;
                                            if (it.isPc) {
                                                try {
                                                    org.json.JSONObject j = new org.json.JSONObject();
                                                    j.put("path", it.path);
                                                    ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-files/delete", j.toString());
                                                } catch (Exception ignored) {}
                                            } else {
                                                ok = deleteRecursive(new File(it.path));
                                                if (ok) scanPaths.add(it.path);
                                            }
                                            if (ok) removed.add(it);
                                        }
                                        if (!scanPaths.isEmpty()) {
                                            try {
                                                android.media.MediaScannerConnection.scanFile(getApplicationContext(),
                                                        scanPaths.toArray(new String[0]), null, null);
                                            } catch (Exception ignored) {}
                                        }
                                        mainHandler.post(new Runnable() {
                                            @Override public void run() {
                                                if (!isAlive()) return;
                                                for (TalqaHubData.FileItem rm : removed) {
                                                    markedPaths.remove(rm.path);
                                                    mediaList.remove(rm);
                                                    rawItems.remove(rm);
                                                }
                                                applyFilterAndSort();
                                                Toast.makeText(TalqaHubActivity.this,
                                                        t("Deleted " + removed.size() + " item(s) \u2713", "\u062a\u0645 \u062d\u0630\u0641 " + removed.size() + " \u0639\u0646\u0635\u0631 \u2713"),
                                                        Toast.LENGTH_SHORT).show();
                                                if (!dlg.isShowing()) return;
                                                if (mediaList.isEmpty()) {
                                                    dlg.dismiss();
                                                } else {
                                                    if (curIdx[0] >= mediaList.size()) curIdx[0] = mediaList.size() - 1;
                                                    if (curIdx[0] < 0) curIdx[0] = 0;
                                                    renderCurrent[0].run();
                                                }
                                            }
                                        });
                                    }
                                });
                            }
                        })
                        .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                        .show();
            }
        };

        syncMarkDeck[0] = new Runnable() {
            @Override public void run() {
                if (markedPaths.isEmpty()) {
                    markDeckWrap.setVisibility(View.GONE);
                    return;
                }
                List<TalqaHubData.FileItem> markedItems = new ArrayList<>();
                java.util.Iterator<String> itPath = markedPaths.iterator();
                while (itPath.hasNext()) {
                    String p = itPath.next();
                    TalqaHubData.FileItem found = null;
                    for (TalqaHubData.FileItem mi : mediaList) {
                        if (p.equals(mi.path)) { found = mi; break; }
                    }
                    if (found != null) markedItems.add(found);
                    else itPath.remove();
                }
                if (markedItems.isEmpty()) {
                    markDeckWrap.setVisibility(View.GONE);
                    return;
                }

                boolean wasHidden = markDeckWrap.getVisibility() != View.VISIBLE;
                markDeckWrap.removeAllViews();

                int n = markedItems.size();
                int showCnt = Math.min(3, n);
                int start = n - showCnt;
                FrameLayout stackBox = new FrameLayout(TalqaHubActivity.this);
                int stackW = dp(36) + (showCnt - 1) * dp(12) + dp(4);
                int stackH = dp(38);
                for (int i = 0; i < showCnt; i++) {
                    TalqaHubData.FileItem mItem = markedItems.get(start + i);
                    ImageView tiv = new ImageView(TalqaHubActivity.this);
                    tiv.setBackground(TalqaTheme.strokeCard(TalqaHubActivity.this, Color.parseColor("#1E202B"), Color.parseColor("#55FFFFFF"), 8));
                    if (Build.VERSION.SDK_INT >= 21) tiv.setClipToOutline(true);
                    Bitmap bmp = previewCache.get(mItem.path);
                    if (bmp == null || bmp.isRecycled()) bmp = thumbCache.get(mItem.path);
                    if (bmp != null && !bmp.isRecycled()) {
                        tiv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        tiv.setImageBitmap(bmp);
                    } else if (mItem.isImage || mItem.isVideo) {
                        bindThumbAsync(tiv, mItem, dp(48));
                    } else {
                        tiv.setScaleType(ImageView.ScaleType.CENTER);
                        tiv.setImageDrawable(MacFileArtDrawable.docList(TalqaHubActivity.this, mItem.name, 22, true));
                    }
                    float rot = 0f;
                    if (showCnt == 2) rot = (i == 0 ? -4f : 4f);
                    else if (showCnt == 3) rot = (i == 0 ? -5f : (i == 2 ? 5f : 0f));
                    tiv.setRotation(rot);
                    FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER_VERTICAL | Gravity.START);
                    tlp.setMarginStart(i * dp(12) + dp(2));
                    stackBox.addView(tiv, tlp);
                }
                markDeckWrap.addView(stackBox, new LinearLayout.LayoutParams(stackW, stackH));

                TextView cntBadge = new TextView(TalqaHubActivity.this);
                cntBadge.setText(String.valueOf(n));
                cntBadge.setTextColor(Color.WHITE);
                cntBadge.setTextSize(13f);
                cntBadge.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                cntBadge.setPadding(dp(8), dp(2), dp(8), dp(2));
                cntBadge.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#E50914"), 99));
                LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cbLp.setMarginStart(dp(7));
                cbLp.setMarginEnd(dp(5));
                markDeckWrap.addView(cntBadge, cbLp);

                int fg = Color.parseColor("#E4E4E7");
                boolean isPcDeck = markedItems.get(0).isPc;
                if (!isPcDeck) {
                    ImageView copyBtn = makeLightboxDockBtn("copy", fg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            clipPaths.clear();
                            clipPaths.addAll(markedPaths);
                            clipMode = "copy";
                            int cnt = clipPaths.size();
                            dlg.dismiss();
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Copied " + cnt + " item(s) — open destination folder and tap Paste",
                                    "\u062a\u0645 \u0646\u0633\u062e " + cnt + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0644\u0635\u0642"), Toast.LENGTH_SHORT).show();
                        }
                    });
                    copyBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "copy", 21, fg));
                    copyBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                    markDeckWrap.addView(copyBtn);

                    ImageView cutBtn = makeLightboxDockBtn("cut", fg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            clipPaths.clear();
                            clipPaths.addAll(markedPaths);
                            clipMode = "cut";
                            int cnt = clipPaths.size();
                            dlg.dismiss();
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Cut " + cnt + " item(s) — open destination folder and tap Move Here",
                                    "\u062a\u0645 \u0642\u0635 " + cnt + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0646\u0642\u0644 \u0647\u0646\u0627"), Toast.LENGTH_SHORT).show();
                        }
                    });
                    cutBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "cut", 21, fg));
                    cutBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                    markDeckWrap.addView(cutBtn);

                    ImageView upBtn = makeLightboxDockBtn("upload", fg, new View.OnClickListener() {
                        @Override public void onClick(View v) { runUploadMarked.run(); }
                    });
                    upBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "upload", 21, fg));
                    upBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                    markDeckWrap.addView(upBtn);

                    ImageView shBtn = makeLightboxDockBtn("share", fg, new View.OnClickListener() {
                        @Override public void onClick(View v) { runShareMarked.run(); }
                    });
                    shBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "share", 21, fg));
                    shBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                    markDeckWrap.addView(shBtn);
                } else {
                    ImageView dlBtn = makeLightboxDockBtn("download", fg, new View.OnClickListener() {
                        @Override public void onClick(View v) { runDownloadMarked.run(); }
                    });
                    dlBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "download", 21, fg));
                    dlBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                    markDeckWrap.addView(dlBtn);
                }

                ImageView delBtn = makeLightboxDockBtn("trash", Color.parseColor("#FF1F26"), new View.OnClickListener() {
                    @Override public void onClick(View v) { runDeleteMarkedOrCurrent.run(); }
                });
                delBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "trash", 21, Color.parseColor("#FF1F26")));
                delBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                markDeckWrap.addView(delBtn);

                ImageView clrBtn = makeLightboxDockBtn("close", Color.parseColor("#A1A1AA"), new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        markedPaths.clear();
                        syncMarkBtnStyle[0].run();
                        syncMarkDeck[0].run();
                    }
                });
                clrBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "close", 21, Color.parseColor("#A1A1AA")));
                clrBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
                markDeckWrap.addView(clrBtn);

                mdWrapLp.bottomMargin = dp(20) + botInsetPx[0] + (activeVideoCtrl[0] != null ? dp(88) : 0);
                markDeckWrap.setLayoutParams(mdWrapLp);
                if (chromeVisible[0]) {
                    markDeckWrap.setVisibility(View.VISIBLE);
                    if (wasHidden) {
                        markDeckWrap.setAlpha(0f);
                        markDeckWrap.setTranslationY(dp(12));
                        markDeckWrap.animate().alpha(1f).translationY(0f).setDuration(160).start();
                    } else {
                        markDeckWrap.setAlpha(1f);
                        markDeckWrap.setTranslationY(0f);
                    }
                } else {
                    markDeckWrap.setVisibility(View.INVISIBLE);
                }
            }
        };

        final int screenW = Math.max(320, getResources().getDisplayMetrics().widthPixels);
        final java.util.Set<String> prefetching = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

        renderCurrent[0] = new Runnable() {
            @Override public void run() {
                if (mediaList.isEmpty()) { dlg.dismiss(); return; }
                if (curIdx[0] < 0) curIdx[0] = mediaList.size() - 1;
                if (curIdx[0] >= mediaList.size()) curIdx[0] = 0;

                final TalqaHubData.FileItem cur = mediaList.get(curIdx[0]);
                final int gen = loadGen.incrementAndGet();
                final int dir = slideDir[0];
                slideDir[0] = 0;

                if (stopMedia[0] != null) {
                    try { stopMedia[0].run(); } catch (Exception ignored) {}
                    stopMedia[0] = null;
                }
                mainHandler.removeCallbacks(autoHideTask);
                activeVideoCtrl[0] = null;
                videoPlaying[0] = false;
                chromeVisible[0] = true;
                topScrim.setAlpha(1f);
                topScrim.setVisibility(View.VISIBLE);
                topHeader.setAlpha(1f);
                topHeader.setVisibility(View.VISIBLE);
                dockDropWrap.setVisibility(View.GONE);
                syncDotsStyle.run();

                infoName.setText(cur.name);
                if (cur.mtime > 0L) {
                    String dtFull = new java.text.SimpleDateFormat("dd MMM yyyy  \u00b7  hh:mm a", Locale.US)
                            .format(new java.util.Date(cur.mtime));
                    infoMeta.setText(dtFull);
                    metaRow.setVisibility(View.VISIBLE);
                } else {
                    metaRow.setVisibility(View.GONE);
                }

                final List<View> oldViews = new ArrayList<>();
                for (int i = 0; i < stage.getChildCount(); i++) oldViews.add(stage.getChildAt(i));
                final FrameLayout slideWrap = new FrameLayout(TalqaHubActivity.this);
                stage.addView(slideWrap, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                if (dir != 0 && !oldViews.isEmpty()) {
                    for (final View ov : oldViews) {
                        if ("has_video".equals(ov.getTag())) {
                            stage.removeView(ov);
                        } else {
                            ov.animate().translationX(-dir * screenW).alpha(0.35f).setDuration(220)
                                    .setInterpolator(new DecelerateInterpolator(2f))
                                    .withEndAction(new Runnable() {
                                        @Override public void run() { stage.removeView(ov); }
                                    }).start();
                        }
                    }
                    slideWrap.setTranslationX(dir * screenW);
                    slideWrap.setAlpha(0.75f);
                    slideWrap.animate().translationX(0f).alpha(1f).setDuration(240)
                            .setInterpolator(new DecelerateInterpolator(2.2f)).start();
                } else {
                    for (View ov : oldViews) stage.removeView(ov);
                }

                dock.removeAllViews();

                final ZoomableImageView[] zivRef = new ZoomableImageView[1];

                if (cur.isImage) {
                    final ZoomableImageView ziv = new ZoomableImageView(TalqaHubActivity.this, new ZoomableImageView.Listener() {
                        @Override public void onZoomChanged(float scale) {}
                        @Override public void onSingleTap() { toggleChrome.run(); }
                        @Override public void onSwipeStep(int delta) {
                            if (mediaList.size() > 1) {
                                slideDir[0] = delta >= 0 ? 1 : -1;
                                curIdx[0] += delta;
                                renderCurrent[0].run();
                            }
                        }
                    });
                    zivRef[0] = ziv;
                    Bitmap hdCached = previewCache.get(cur.path);
                    if (hdCached != null && !hdCached.isRecycled()) {
                        ziv.setImageBitmap(hdCached);
                    } else {
                        Bitmap quick = thumbCache.get(cur.path);
                        if (quick != null && !quick.isRecycled()) ziv.setImageBitmap(quick);
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                final Bitmap hd = cur.isPc
                                        ? TalqaHubData.fetchPcThumb(TalqaHubActivity.this, cur.path, 1600)
                                        : decodeLocalPreviewBitmap(cur.path, 2048);
                                if (hd != null) previewCache.put(cur.path, hd);
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (!isAlive() || !dlg.isShowing() || gen != loadGen.get()) return;
                                        if (hd != null) ziv.setImageBitmap(hd);
                                    }
                                });
                            }
                        });
                    }
                    slideWrap.addView(ziv, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    if (mediaList.size() > 1) {
                        for (int off : new int[]{ 1, -1 }) {
                            int nIdx = (curIdx[0] + off + mediaList.size()) % mediaList.size();
                            final TalqaHubData.FileItem nb = mediaList.get(nIdx);
                            if (nb.isImage && previewCache.get(nb.path) == null && prefetching.add(nb.path)) {
                                ioExec.execute(new Runnable() {
                                    @Override public void run() {
                                        try {
                                            if (!isAlive() || !dlg.isShowing()) return;
                                            Bitmap b = nb.isPc
                                                    ? TalqaHubData.fetchPcThumb(TalqaHubActivity.this, nb.path, 1600)
                                                    : decodeLocalPreviewBitmap(nb.path, 2048);
                                            if (b != null) previewCache.put(nb.path, b);
                                        } finally {
                                            prefetching.remove(nb.path);
                                        }
                                    }
                                });
                            }
                        }
                    }
                } else if (cur.isVideo && !cur.isPc) {
                    slideWrap.setTag("has_video");
                    final android.widget.VideoView vv = new android.widget.VideoView(TalqaHubActivity.this);
                    FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
                    slideWrap.addView(vv, vlp);

                    // Full-screen swipe + tap gesture layer over VideoView (below vCtrl)
                    View videoTouchLayer = new View(TalqaHubActivity.this);
                    videoTouchLayer.setBackgroundColor(Color.TRANSPARENT);
                    videoTouchLayer.setOnTouchListener(new View.OnTouchListener() {
                        float downX = 0f, downY = 0f;
                        long downTs = 0L;
                        boolean draggingHoriz = false;
                        @Override public boolean onTouch(View v, MotionEvent e) {
                            int act = e.getActionMasked();
                            if (act == MotionEvent.ACTION_DOWN) {
                                downX = e.getX();
                                downY = e.getY();
                                downTs = SystemClock.uptimeMillis();
                                draggingHoriz = false;
                                return true;
                            }
                            if (act == MotionEvent.ACTION_MOVE) {
                                float dx = e.getX() - downX;
                                float dy = e.getY() - downY;
                                if (!draggingHoriz && mediaList.size() > 1
                                        && Math.abs(dx) > dp(14) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                                    draggingHoriz = true;
                                }
                                if (draggingHoriz) {
                                    slideWrap.setTranslationX(dx * 0.25f);
                                }
                                return true;
                            }
                            if (act == MotionEvent.ACTION_UP) {
                                float dx = e.getX() - downX;
                                float dy = e.getY() - downY;
                                if (draggingHoriz && mediaList.size() > 1) {
                                    long dt = Math.max(1L, SystemClock.uptimeMillis() - downTs);
                                    float vel = Math.abs(dx) / dt;
                                    if (Math.abs(dx) > dp(52) || (Math.abs(dx) > dp(24) && vel > 0.35f)) {
                                        int delta = dx < 0 ? 1 : -1;
                                        slideDir[0] = delta;
                                        curIdx[0] += delta;
                                        renderCurrent[0].run();
                                    } else {
                                        slideWrap.animate().translationX(0f).setDuration(140).start();
                                    }
                                } else if (Math.hypot(dx, dy) < dp(12)) {
                                    toggleChrome.run();
                                } else {
                                    slideWrap.animate().translationX(0f).setDuration(120).start();
                                }
                                return true;
                            }
                            if (act == MotionEvent.ACTION_CANCEL) {
                                if (draggingHoriz) slideWrap.animate().translationX(0f).setDuration(120).start();
                                return true;
                            }
                            return false;
                        }
                    });
                    slideWrap.addView(videoTouchLayer, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    // Sleek PC-Style Floating Glass Video Controls Bar
                    LinearLayout vCtrl = new LinearLayout(TalqaHubActivity.this);
                    vCtrl.setOrientation(LinearLayout.VERTICAL);
                    vCtrl.setPadding(dp(14), dp(10), dp(14), dp(10));
                    vCtrl.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#D914161D"), 18));
                    activeVideoCtrl[0] = vCtrl;

                    final android.widget.SeekBar vSeek = new android.widget.SeekBar(TalqaHubActivity.this);
                    vSeek.getProgressDrawable().setColorFilter(pal.accentBg, android.graphics.PorterDuff.Mode.SRC_IN);
                    vSeek.getThumb().setColorFilter(Color.parseColor("#FFFFFF"), android.graphics.PorterDuff.Mode.SRC_IN);
                    vCtrl.addView(vSeek, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                    LinearLayout vRow = new LinearLayout(TalqaHubActivity.this);
                    vRow.setOrientation(LinearLayout.HORIZONTAL);
                    vRow.setGravity(Gravity.CENTER_VERTICAL);
                    vRow.setPadding(0, dp(4), 0, 0);

                    boolean hasMulti = mediaList.size() > 1;
                    int btnSz = dp(hasMulti ? 34 : 38);
                    if (hasMulti) {
                        ImageView vPrevBtn = makeLightboxDockBtn("prev", Color.parseColor("#E4E4E7"), new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                slideDir[0] = -1;
                                curIdx[0] -= 1;
                                renderCurrent[0].run();
                            }
                        });
                        vPrevBtn.setLayoutParams(new LinearLayout.LayoutParams(btnSz, btnSz));
                        vRow.addView(vPrevBtn);
                    }

                    final ImageView vPlayBtn = makeLightboxDockBtn("play_pause", Color.WHITE, null);
                    vPlayBtn.setLayoutParams(new LinearLayout.LayoutParams(btnSz, btnSz));
                    vRow.addView(vPlayBtn);

                    if (hasMulti) {
                        ImageView vNextBtn = makeLightboxDockBtn("next", Color.parseColor("#E4E4E7"), new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                slideDir[0] = 1;
                                curIdx[0] += 1;
                                renderCurrent[0].run();
                            }
                        });
                        vNextBtn.setLayoutParams(new LinearLayout.LayoutParams(btnSz, btnSz));
                        vRow.addView(vNextBtn);
                    }

                    TextView vBack10 = new TextView(TalqaHubActivity.this);
                    vBack10.setText("-10s");
                    vBack10.setTextColor(Color.parseColor("#E4E4E7"));
                    vBack10.setTextSize(11f);
                    vBack10.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    vBack10.setPadding(dp(9), dp(5), dp(9), dp(5));
                    vBack10.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#1AFFFFFF"), 99), Color.parseColor("#33FFFFFF")));
                    vRow.addView(vBack10);

                    TextView vFwd10 = new TextView(TalqaHubActivity.this);
                    vFwd10.setText("+10s");
                    vFwd10.setTextColor(Color.parseColor("#E4E4E7"));
                    vFwd10.setTextSize(11f);
                    vFwd10.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    vFwd10.setPadding(dp(9), dp(5), dp(9), dp(5));
                    vFwd10.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#1AFFFFFF"), 99), Color.parseColor("#33FFFFFF")));
                    LinearLayout.LayoutParams f10Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    f10Lp.setMarginStart(dp(6));
                    vRow.addView(vFwd10, f10Lp);

                    final TextView vTime = new TextView(TalqaHubActivity.this);
                    vTime.setText("0:00 / 0:00");
                    vTime.setTextColor(Color.parseColor("#A1A1AA"));
                    vTime.setTextSize(11f);
                    vTime.setTypeface(Typeface.MONOSPACE);
                    vTime.setGravity(Gravity.END);
                    vRow.addView(vTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    final boolean[] muted = new boolean[]{ false };
                    final android.media.MediaPlayer[] mpRef = new android.media.MediaPlayer[]{ null };
                    final ImageView vMuteBtn = makeLightboxDockBtn("vol_up", Color.parseColor("#E4E4E7"), null);
                    vMuteBtn.setLayoutParams(new LinearLayout.LayoutParams(btnSz, btnSz));
                    vRow.addView(vMuteBtn);
                    vCtrl.addView(vRow);

                    FrameLayout.LayoutParams vcLp = new FrameLayout.LayoutParams(
                            Math.min(dp(420), Math.round(getResources().getDisplayMetrics().widthPixels * 0.92f)),
                            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                    vcLp.bottomMargin = dp(18) + botInsetPx[0];
                    slideWrap.addView(vCtrl, vcLp);

                    final boolean[] seeking = new boolean[]{ false };
                    final Runnable[] ticker = new Runnable[1];
                    ticker[0] = new Runnable() {
                        @Override public void run() {
                            if (!dlg.isShowing() || gen != loadGen.get()) return;
                            try {
                                int dur = vv.getDuration();
                                int pos = vv.getCurrentPosition();
                                if (dur > 0 && !seeking[0]) {
                                    vSeek.setMax(dur);
                                    vSeek.setProgress(pos);
                                }
                                vTime.setText(fmtMediaMs(pos) + " / " + fmtMediaMs(dur));
                            } catch (Exception ignored) {}
                            mainHandler.postDelayed(this, 250L);
                        }
                    };

                    vv.setVideoPath(cur.path);
                    vv.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
                        @Override public void onPrepared(android.media.MediaPlayer mp) {
                            mpRef[0] = mp;
                            mp.setLooping(true);
                            if (muted[0]) mp.setVolume(0f, 0f);
                            vv.start();
                            videoPlaying[0] = true;
                            mainHandler.post(ticker[0]);
                            scheduleVideoAutoHide[0].run();
                        }
                    });
                    vPlayBtn.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (vv.isPlaying()) {
                                vv.pause();
                                videoPlaying[0] = false;
                                mainHandler.removeCallbacks(autoHideTask);
                            } else {
                                vv.start();
                                videoPlaying[0] = true;
                                scheduleVideoAutoHide[0].run();
                            }
                        }
                    });
                    vBack10.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            try { vv.seekTo(Math.max(0, vv.getCurrentPosition() - 10000)); } catch (Exception ignored) {}
                            scheduleVideoAutoHide[0].run();
                        }
                    });
                    vFwd10.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            try { vv.seekTo(Math.min(vv.getDuration(), vv.getCurrentPosition() + 10000)); } catch (Exception ignored) {}
                            scheduleVideoAutoHide[0].run();
                        }
                    });
                    vMuteBtn.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            muted[0] = !muted[0];
                            vMuteBtn.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, muted[0] ? "vol_mute" : "vol_up", 17, Color.parseColor("#E4E4E7")));
                            if (mpRef[0] != null) try { mpRef[0].setVolume(muted[0] ? 0f : 1f, muted[0] ? 0f : 1f); } catch (Exception ignored) {}
                            scheduleVideoAutoHide[0].run();
                        }
                    });
                    vSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                        @Override public void onProgressChanged(android.widget.SeekBar sb, int p, boolean fromUser) {
                            if (fromUser) vTime.setText(fmtMediaMs(p) + " / " + fmtMediaMs(vv.getDuration()));
                        }
                        @Override public void onStartTrackingTouch(android.widget.SeekBar sb) {
                            seeking[0] = true;
                            mainHandler.removeCallbacks(autoHideTask);
                        }
                        @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                            seeking[0] = false;
                            try { vv.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                            scheduleVideoAutoHide[0].run();
                        }
                    });

                    stopMedia[0] = new Runnable() {
                        @Override public void run() {
                            videoPlaying[0] = false;
                            mainHandler.removeCallbacks(autoHideTask);
                            mainHandler.removeCallbacks(ticker[0]);
                            try { vv.stopPlayback(); } catch (Exception ignored) {}
                        }
                    };
                } else if (cur.isAudio && !cur.isPc) {
                    LinearLayout aCard = new LinearLayout(TalqaHubActivity.this);
                    aCard.setOrientation(LinearLayout.VERTICAL);
                    aCard.setGravity(Gravity.CENTER_HORIZONTAL);
                    aCard.setPadding(dp(22), dp(24), dp(22), dp(20));
                    aCard.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#16181F"), 24));

                    ImageView aArt = new ImageView(TalqaHubActivity.this);
                    aArt.setImageDrawable(MacFileArtDrawable.docGrid(TalqaHubActivity.this, cur.name, 88, true));
                    aCard.addView(aArt, new LinearLayout.LayoutParams(dp(88), dp(108)));

                    TextView aNm = new TextView(TalqaHubActivity.this);
                    aNm.setText(cur.name);
                    aNm.setTextColor(Color.parseColor("#FAFAFA"));
                    aNm.setTextSize(15f);
                    aNm.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    aNm.setGravity(Gravity.CENTER);
                    aNm.setMaxLines(2);
                    aNm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    LinearLayout.LayoutParams anLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    anLp.topMargin = dp(12);
                    aCard.addView(aNm, anLp);

                    final android.widget.SeekBar aSeek = new android.widget.SeekBar(TalqaHubActivity.this);
                    aSeek.getProgressDrawable().setColorFilter(Color.parseColor("#F4F4F5"), android.graphics.PorterDuff.Mode.SRC_IN);
                    aSeek.getThumb().setColorFilter(Color.parseColor("#FFFFFF"), android.graphics.PorterDuff.Mode.SRC_IN);
                    LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    asLp.topMargin = dp(16);
                    aCard.addView(aSeek, asLp);

                    LinearLayout aRow = new LinearLayout(TalqaHubActivity.this);
                    aRow.setOrientation(LinearLayout.HORIZONTAL);
                    aRow.setGravity(Gravity.CENTER_VERTICAL);
                    aRow.setPadding(0, dp(6), 0, 0);

                    boolean aHasMulti = mediaList.size() > 1;
                    int aBtnSz = dp(aHasMulti ? 34 : 38);
                    if (aHasMulti) {
                        ImageView aPrevBtn = makeLightboxDockBtn("prev", Color.parseColor("#E4E4E7"), new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                slideDir[0] = -1;
                                curIdx[0] -= 1;
                                renderCurrent[0].run();
                            }
                        });
                        aPrevBtn.setLayoutParams(new LinearLayout.LayoutParams(aBtnSz, aBtnSz));
                        aRow.addView(aPrevBtn);
                    }

                    final ImageView aPlayBtn = makeLightboxDockBtn("play_pause", Color.WHITE, null);
                    aPlayBtn.setLayoutParams(new LinearLayout.LayoutParams(aBtnSz, aBtnSz));
                    aRow.addView(aPlayBtn);

                    if (aHasMulti) {
                        ImageView aNextBtn = makeLightboxDockBtn("next", Color.parseColor("#E4E4E7"), new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                slideDir[0] = 1;
                                curIdx[0] += 1;
                                renderCurrent[0].run();
                            }
                        });
                        aNextBtn.setLayoutParams(new LinearLayout.LayoutParams(aBtnSz, aBtnSz));
                        aRow.addView(aNextBtn);

                        slideWrap.setOnTouchListener(new View.OnTouchListener() {
                            float downX = 0f, downY = 0f;
                            long downTs = 0L;
                            boolean draggingHoriz = false;
                            @Override public boolean onTouch(View v, MotionEvent e) {
                                int act = e.getActionMasked();
                                if (act == MotionEvent.ACTION_DOWN) {
                                    downX = e.getX(); downY = e.getY(); downTs = SystemClock.uptimeMillis(); draggingHoriz = false;
                                    return true;
                                }
                                if (act == MotionEvent.ACTION_MOVE) {
                                    float dx = e.getX() - downX, dy = e.getY() - downY;
                                    if (!draggingHoriz && Math.abs(dx) > dp(14) && Math.abs(dx) > Math.abs(dy) * 1.25f) draggingHoriz = true;
                                    if (draggingHoriz) slideWrap.setTranslationX(dx * 0.25f);
                                    return true;
                                }
                                if (act == MotionEvent.ACTION_UP) {
                                    float dx = e.getX() - downX;
                                    if (draggingHoriz) {
                                        long dt = Math.max(1L, SystemClock.uptimeMillis() - downTs);
                                        if (Math.abs(dx) > dp(52) || (Math.abs(dx) > dp(24) && (Math.abs(dx) / dt) > 0.35f)) {
                                            int delta = dx < 0 ? 1 : -1;
                                            slideDir[0] = delta;
                                            curIdx[0] += delta;
                                            renderCurrent[0].run();
                                        } else {
                                            slideWrap.animate().translationX(0f).setDuration(140).start();
                                        }
                                    }
                                    return true;
                                }
                                if (act == MotionEvent.ACTION_CANCEL && draggingHoriz) {
                                    slideWrap.animate().translationX(0f).setDuration(120).start();
                                    return true;
                                }
                                return false;
                            }
                        });
                    }

                    TextView aBack10 = new TextView(TalqaHubActivity.this);
                    aBack10.setText("-10s");
                    aBack10.setTextColor(Color.parseColor("#E4E4E7"));
                    aBack10.setTextSize(11f);
                    aBack10.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    aBack10.setPadding(dp(9), dp(5), dp(9), dp(5));
                    aBack10.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#1AFFFFFF"), 99), Color.parseColor("#33FFFFFF")));
                    aRow.addView(aBack10);

                    TextView aFwd10 = new TextView(TalqaHubActivity.this);
                    aFwd10.setText("+10s");
                    aFwd10.setTextColor(Color.parseColor("#E4E4E7"));
                    aFwd10.setTextSize(11f);
                    aFwd10.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    aFwd10.setPadding(dp(9), dp(5), dp(9), dp(5));
                    aFwd10.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#1AFFFFFF"), 99), Color.parseColor("#33FFFFFF")));
                    LinearLayout.LayoutParams afLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    afLp.setMarginStart(dp(6));
                    aRow.addView(aFwd10, afLp);

                    final TextView aTime = new TextView(TalqaHubActivity.this);
                    aTime.setText("0:00 / 0:00");
                    aTime.setTextColor(Color.parseColor("#A1A1AA"));
                    aTime.setTextSize(11.5f);
                    aTime.setTypeface(Typeface.MONOSPACE);
                    aTime.setGravity(Gravity.END);
                    aRow.addView(aTime, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    aCard.addView(aRow);

                    int cw = Math.min(dp(360), Math.round(getResources().getDisplayMetrics().widthPixels * 0.88f));
                    slideWrap.addView(aCard, new FrameLayout.LayoutParams(cw, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

                    final android.media.MediaPlayer amp = new android.media.MediaPlayer();
                    final boolean[] aSeeking = new boolean[]{ false };
                    final Runnable[] aTick = new Runnable[1];
                    aTick[0] = new Runnable() {
                        @Override public void run() {
                            if (!dlg.isShowing() || gen != loadGen.get()) return;
                            try {
                                int dur = amp.getDuration();
                                int pos = amp.getCurrentPosition();
                                if (dur > 0 && !aSeeking[0]) {
                                    aSeek.setMax(dur);
                                    aSeek.setProgress(pos);
                                }
                                aTime.setText(fmtMediaMs(pos) + " / " + fmtMediaMs(dur));
                            } catch (Exception ignored) {}
                            mainHandler.postDelayed(this, 250L);
                        }
                    };
                    try {
                        amp.setDataSource(cur.path);
                        amp.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
                            @Override public void onPrepared(android.media.MediaPlayer mp) {
                                mp.start();
                                mainHandler.post(aTick[0]);
                            }
                        });
                        amp.setOnCompletionListener(new android.media.MediaPlayer.OnCompletionListener() {
                            @Override public void onCompletion(android.media.MediaPlayer mp) {
                                aSeek.setProgress(0);
                            }
                        });
                        amp.prepareAsync();
                    } catch (Exception ignored) {}

                    aPlayBtn.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            try { if (amp.isPlaying()) amp.pause(); else amp.start(); } catch (Exception ignored) {}
                        }
                    });
                    aBack10.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            try { amp.seekTo(Math.max(0, amp.getCurrentPosition() - 10000)); } catch (Exception ignored) {}
                        }
                    });
                    aFwd10.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            try { amp.seekTo(Math.min(amp.getDuration(), amp.getCurrentPosition() + 10000)); } catch (Exception ignored) {}
                        }
                    });
                    aSeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                        @Override public void onProgressChanged(android.widget.SeekBar sb, int p, boolean fromUser) {
                            if (fromUser) try { aTime.setText(fmtMediaMs(p) + " / " + fmtMediaMs(amp.getDuration())); } catch (Exception ignored) {}
                        }
                        @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { aSeeking[0] = true; }
                        @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {
                            aSeeking[0] = false;
                            try { amp.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                        }
                    });

                    stopMedia[0] = new Runnable() {
                        @Override public void run() {
                            mainHandler.removeCallbacks(aTick[0]);
                            try { amp.stop(); } catch (Exception ignored) {}
                            try { amp.release(); } catch (Exception ignored) {}
                        }
                    };
                } else if (".pdf".equalsIgnoreCase(cur.ext) && !cur.isPc && Build.VERSION.SDK_INT >= 21) {
                    ScrollView pdfScroll = new ScrollView(TalqaHubActivity.this);
                    pdfScroll.setFillViewport(true);
                    final LinearLayout pdfPages = new LinearLayout(TalqaHubActivity.this);
                    pdfPages.setOrientation(LinearLayout.VERTICAL);
                    pdfPages.setGravity(Gravity.CENTER_HORIZONTAL);
                    pdfPages.setPadding(dp(12), dp(76), dp(12), dp(96));
                    pdfScroll.addView(pdfPages);
                    slideWrap.addView(pdfScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    final TextView pdfLoading = new TextView(TalqaHubActivity.this);
                    pdfLoading.setText(t("Rendering PDF...", "\u062c\u0627\u0631\u064a \u0641\u062a\u062d PDF..."));
                    pdfLoading.setTextColor(Color.parseColor("#A1A1AA"));
                    pdfLoading.setTextSize(13f);
                    pdfPages.addView(pdfLoading);

                    final android.os.ParcelFileDescriptor[] pfdRef = new android.os.ParcelFileDescriptor[]{ null };
                    final android.graphics.pdf.PdfRenderer[] prRef = new android.graphics.pdf.PdfRenderer[]{ null };
                    stopMedia[0] = new Runnable() {
                        @Override public void run() {
                            if (prRef[0] != null) try { prRef[0].close(); } catch (Exception ignored) {}
                            if (pfdRef[0] != null) try { pfdRef[0].close(); } catch (Exception ignored) {}
                        }
                    };

                    ioExec.execute(new Runnable() {
                        @Override public void run() {
                            try {
                                pfdRef[0] = android.os.ParcelFileDescriptor.open(new File(cur.path), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                                prRef[0] = new android.graphics.pdf.PdfRenderer(pfdRef[0]);
                                final int totalPages = prRef[0].getPageCount();
                                final int renderCap = Math.min(25, totalPages);
                                int targetW = Math.min(1200, Math.round(getResources().getDisplayMetrics().widthPixels * 0.92f));
                                for (int i = 0; i < renderCap; i++) {
                                    if (!isAlive() || gen != loadGen.get()) break;
                                    android.graphics.pdf.PdfRenderer.Page page = prRef[0].openPage(i);
                                    int bw = targetW;
                                    int bh = Math.max(100, Math.round((float) page.getHeight() * bw / Math.max(1, page.getWidth())));
                                    final Bitmap pageBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                                    pageBmp.eraseColor(Color.WHITE);
                                    page.render(pageBmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                    page.close();
                                    final int pageNum = i + 1;
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (!isAlive() || !dlg.isShowing() || gen != loadGen.get()) {
                                                pageBmp.recycle();
                                                return;
                                            }
                                            if (pageNum == 1) pdfPages.removeAllViews();
                                            ImageView pv = new ImageView(TalqaHubActivity.this);
                                            pv.setAdjustViewBounds(true);
                                            pv.setImageBitmap(pageBmp);
                                            pv.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.WHITE, 10));
                                            if (Build.VERSION.SDK_INT >= 21) pv.setClipToOutline(true);
                                            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                                            plp.bottomMargin = dp(10);
                                            pdfPages.addView(pv, plp);
                                        }
                                    });
                                }
                                if (totalPages > renderCap) {
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (!isAlive() || !dlg.isShowing() || gen != loadGen.get()) return;
                                            TextView openFull = new TextView(TalqaHubActivity.this);
                                            openFull.setText(t("Open all " + totalPages + " pages externally", "\u0641\u062a\u062d \u0643\u0644 \u0627\u0644\u0635\u0641\u062d\u0627\u062a (" + totalPages + ")"));
                                            openFull.setTextColor(Color.parseColor("#09090B"));
                                            openFull.setTextSize(13f);
                                            openFull.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                                            openFull.setPadding(dp(18), dp(11), dp(18), dp(11));
                                            openFull.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#F4F4F5"), 99), Color.parseColor("#26000000")));
                                            openFull.setOnClickListener(new View.OnClickListener() {
                                                @Override public void onClick(View v) { openLocalFile(new File(cur.path)); }
                                            });
                                            pdfPages.addView(openFull);
                                        }
                                    });
                                }
                            } catch (Throwable err) {
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (dlg.isShowing() && gen == loadGen.get()) {
                                            pdfLoading.setText(t("Tap Open With below to view this PDF", "\u0627\u0636\u063a\u0637 \u0641\u062a\u062d \u0628\u0648\u0627\u0633\u0637\u0629 \u0628\u0627\u0644\u0623\u0633\u0641\u0644 \u0644\u0639\u0631\u0636 \u0627\u0644\u0645\u0644\u0641"));
                                        }
                                    }
                                });
                            }
                        }
                    });
                } else if (isTextPreviewExt(cur.ext) && !cur.isPc) {
                    LinearLayout tCard = new LinearLayout(TalqaHubActivity.this);
                    tCard.setOrientation(LinearLayout.VERTICAL);
                    tCard.setPadding(dp(14), dp(14), dp(14), dp(14));
                    tCard.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#12141B"), 18));

                    ScrollView tScroll = new ScrollView(TalqaHubActivity.this);
                    final TextView codeTv = new TextView(TalqaHubActivity.this);
                    codeTv.setText(t("Loading text...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u0645\u064a\u0644..."));
                    codeTv.setTextColor(Color.parseColor("#E4E4E7"));
                    codeTv.setTextSize(12f);
                    codeTv.setTypeface(Typeface.MONOSPACE);
                    codeTv.setTextIsSelectable(true);
                    tScroll.addView(codeTv);
                    tCard.addView(tScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                    FrameLayout.LayoutParams tcLp = new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                    tcLp.setMargins(dp(14), dp(76), dp(14), dp(92));
                    slideWrap.addView(tCard, tcLp);

                    ioExec.execute(new Runnable() {
                        @Override public void run() {
                            String txt = "";
                            try {
                                File f = new File(cur.path);
                                int cap = (int) Math.min(200 * 1024L, Math.max(0L, f.length()));
                                byte[] buf = new byte[cap];
                                FileInputStream fis = new FileInputStream(f);
                                int off = 0, rd;
                                while (off < cap && (rd = fis.read(buf, off, cap - off)) > 0) off += rd;
                                fis.close();
                                txt = new String(buf, 0, off, "UTF-8");
                                if (f.length() > cap) txt += "\n\n... (" + TalqaHubData.fmtBytes(f.length() - cap) + " more)";
                            } catch (Exception e) {
                                txt = t("Could not read file", "\u062a\u0639\u0630\u0631 \u0642\u0631\u0627\u0621\u0629 \u0627\u0644\u0645\u0644\u0641");
                            }
                            final String outTxt = txt;
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (dlg.isShowing() && gen == loadGen.get()) codeTv.setText(outTxt);
                                }
                            });
                        }
                    });
                } else {
                    LinearLayout fCard = new LinearLayout(TalqaHubActivity.this);
                    fCard.setOrientation(LinearLayout.VERTICAL);
                    fCard.setGravity(Gravity.CENTER_HORIZONTAL);
                    fCard.setPadding(dp(24), dp(26), dp(24), dp(24));
                    fCard.setBackground(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#16181F"), 22));

                    ImageView fArt = new ImageView(TalqaHubActivity.this);
                    fArt.setImageDrawable(MacFileArtDrawable.docGrid(TalqaHubActivity.this, cur.name, 96, true));
                    fCard.addView(fArt, new LinearLayout.LayoutParams(dp(96), dp(118)));

                    TextView fNm = new TextView(TalqaHubActivity.this);
                    fNm.setText(cur.name);
                    fNm.setTextColor(Color.parseColor("#FAFAFA"));
                    fNm.setTextSize(15f);
                    fNm.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    fNm.setGravity(Gravity.CENTER);
                    fNm.setMaxLines(2);
                    fNm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    LinearLayout.LayoutParams fnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    fnLp.topMargin = dp(14);
                    fCard.addView(fNm, fnLp);

                    TextView fMt = new TextView(TalqaHubActivity.this);
                    String dt = TalqaHubData.fmtDateTime(cur.mtime, isAr(), false);
                    fMt.setText(TalqaHubData.fmtBytes(cur.size) + (dt.isEmpty() ? "" : (" \u00b7 " + dt)));
                    fMt.setTextColor(Color.parseColor("#A1A1AA"));
                    fMt.setTextSize(12f);
                    fMt.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams fmLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    fmLp.topMargin = dp(4);
                    fmLp.bottomMargin = dp(18);
                    fCard.addView(fMt, fmLp);

                    TextView priBtn = new TextView(TalqaHubActivity.this);
                    priBtn.setText(cur.isPc ? t("Download to Phone", "\u062a\u062d\u0645\u064a\u0644 \u0639\u0644\u0649 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644") : t("Open With...", "\u0641\u062a\u062d \u0628\u0648\u0627\u0633\u0637\u0629..."));
                    priBtn.setTextColor(Color.parseColor("#09090B"));
                    priBtn.setTextSize(13.5f);
                    priBtn.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    priBtn.setGravity(Gravity.CENTER);
                    priBtn.setPadding(dp(22), dp(11), dp(22), dp(11));
                    priBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.parseColor("#F4F4F5"), 99), Color.parseColor("#26000000")));
                    priBtn.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (cur.isPc) downloadPcItem(cur);
                            else openLocalFile(new File(cur.path));
                        }
                    });
                    fCard.addView(priBtn);

                    int cw = Math.min(dp(340), Math.round(getResources().getDisplayMetrics().widthPixels * 0.86f));
                    slideWrap.addView(fCard, new FrameLayout.LayoutParams(cw, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
                }

                int iconFg = Color.parseColor("#E4E4E7");
                if (cur.isPc) {
                    dock.addView(makeLightboxDockBtn("download", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            if (!markedPaths.isEmpty()) runDownloadMarked.run();
                            else downloadPcItem(cur);
                        }
                    }));
                    dock.addView(makeLightboxDockBtn("display", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) { dockDropWrap.setVisibility(View.GONE); openPcItemOnPc(cur); }
                    }));
                    dock.addView(makeLightboxDockBtn("trash", Color.parseColor("#FF1F26"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            runDeleteMarkedOrCurrent.run();
                        }
                    }));
                } else {
                    dock.addView(makeLightboxDockBtn("copy", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            clipPaths.clear();
                            if (!markedPaths.isEmpty()) clipPaths.addAll(markedPaths);
                            else clipPaths.add(cur.path);
                            clipMode = "copy";
                            int cnt = clipPaths.size();
                            dlg.dismiss();
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Copied " + cnt + " item(s) — open destination folder and tap Paste",
                                    "\u062a\u0645 \u0646\u0633\u062e " + cnt + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0644\u0635\u0642"), Toast.LENGTH_SHORT).show();
                        }
                    }));
                    dock.addView(makeLightboxDockBtn("cut", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            clipPaths.clear();
                            if (!markedPaths.isEmpty()) clipPaths.addAll(markedPaths);
                            else clipPaths.add(cur.path);
                            clipMode = "cut";
                            int cnt = clipPaths.size();
                            dlg.dismiss();
                            syncPasteBarUi();
                            Toast.makeText(TalqaHubActivity.this, t("Cut " + cnt + " item(s) — open destination folder and tap Move Here",
                                    "\u062a\u0645 \u0642\u0635 " + cnt + " \u0639\u0646\u0635\u0631 \u2014 \u0627\u0641\u062a\u062d \u0627\u0644\u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0637\u0644\u0648\u0628 \u0648\u0627\u0636\u063a\u0637 \u0646\u0642\u0644 \u0647\u0646\u0627"), Toast.LENGTH_SHORT).show();
                        }
                    }));
                    dock.addView(makeLightboxDockBtn("upload", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            if (!markedPaths.isEmpty()) runUploadMarked.run();
                            else sendLocalItemToPc(cur, cur.name);
                        }
                    }));
                    if (cur.isImage || cur.isVideo) {
                        dock.addView(makeLightboxDockBtn("bolt", iconFg, new View.OnClickListener() {
                            @Override public void onClick(View v) { dockDropWrap.setVisibility(View.GONE); compressSingleLocalItem(cur); }
                        }));
                    }
                    dock.addView(makeLightboxDockBtn("share", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            if (!markedPaths.isEmpty()) runShareMarked.run();
                            else shareLocalFile(new File(cur.path));
                        }
                    }));
                    dock.addView(makeLightboxDockBtn("edit", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            promptRenameLocalItem(cur, new Runnable() {
                                @Override public void run() {
                                    if (dlg.isShowing()) infoName.setText(cur.name);
                                }
                            });
                        }
                    }));
                    dock.addView(makeLightboxDockBtn("arrow_up_right", iconFg, new View.OnClickListener() {
                        @Override public void onClick(View v) { dockDropWrap.setVisibility(View.GONE); openLocalFile(new File(cur.path)); }
                    }));
                    dock.addView(makeLightboxDockBtn("trash", Color.parseColor("#FF1F26"), new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            dockDropWrap.setVisibility(View.GONE);
                            runDeleteMarkedOrCurrent.run();
                        }
                    }));
                }
                syncMarkBtnStyle[0].run();
                syncMarkDeck[0].run();
            }
        };

        renderCurrent[0].run();
        Window dw = dlg.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.parseColor("#FF08080B")));
            dw.setWindowAnimations(0);
            if (Build.VERSION.SDK_INT >= 21) {
                dw.setStatusBarColor(Color.parseColor("#FF08080B"));
                dw.setNavigationBarColor(Color.parseColor("#FF08080B"));
            }
        }
        dlg.setContentView(root);
        dlg.show();
    }

    private void downloadPcItem(final TalqaHubData.FileItem it) {
        Toast.makeText(this, t("Downloading from PC...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u0645\u064a\u0644 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final File saved = TalqaHubData.downloadPcFile(TalqaHubActivity.this, it.path, it.name);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (saved != null) {
                            Toast.makeText(TalqaHubActivity.this, t("Saved to Downloads/TalqaPhone ✓", "\u062a\u0645 \u0627\u0644\u062d\u0641\u0638 \u0641\u064a Downloads/TalqaPhone \u2713"), Toast.LENGTH_SHORT).show();
                            openLocalFile(saved);
                        } else {
                            Toast.makeText(TalqaHubActivity.this, t("Download failed", "\u0641\u0634\u0644 \u0627\u0644\u062a\u062d\u0645\u064a\u0644"), Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        });
    }

    private void openPcItemOnPc(final TalqaHubData.FileItem it) {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                try {
                    org.json.JSONObject j = new org.json.JSONObject();
                    j.put("path", it.path);
                    final boolean ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-files/open", j.toString());
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(TalqaHubActivity.this,
                                    ok ? t("Opened on PC ↗", "\u062a\u0645 \u0627\u0644\u0641\u062a\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2197") : t("Failed to open on PC", "\u0641\u0634\u0644 \u0627\u0644\u0641\u062a\u062d"),
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception ignored) {}
            }
        });
    }

    private void confirmDeletePcItem(final TalqaHubData.FileItem it) {
        TalqaTheme.dialog(this)
                .setTitle(t("Delete on PC?", "\u062d\u0630\u0641 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631\u061f"))
                .setMessage(it.name)
                .setPositiveButton(t("Delete", "\u062d\u0630\u0641"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                try {
                                    org.json.JSONObject j = new org.json.JSONObject();
                                    j.put("path", it.path);
                                    final boolean ok = TalqaHubData.pcPostJson(TalqaHubActivity.this, "/api/pc-files/delete", j.toString());
                                    mainHandler.post(new Runnable() {
                                        @Override public void run() {
                                            if (ok) {
                                                rawItems.remove(it);
                                                applyFilterAndSort();
                                                Toast.makeText(TalqaHubActivity.this, t("Deleted from PC ✓", "\u062a\u0645 \u0627\u0644\u062d\u0630\u0641 \u0645\u0646 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u2713"), Toast.LENGTH_SHORT).show();
                                            }
                                        }
                                    });
                                } catch (Exception ignored) {}
                            }
                        });
                    }
                })
                .setNegativeButton(t("Cancel", "\u0625\u0644\u063a\u0627\u0621"), null)
                .show();
    }

    // ==================== FAST RECYCLED ADAPTER + ASYNC THUMBNAILS ====================

    private void bindThumbAsync(final ImageView iv, final TalqaHubData.FileItem it, final int reqPx) {
        final String key = it.path;
        iv.setTag(key);
        if (it.pkgName != null && !it.pkgName.isEmpty()) {
            Drawable cached = appIconCache.get(it.pkgName);
            if (cached != null) {
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageDrawable(cached);
                return;
            }
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageDrawable(sfIcon("apps", 20, "#9CA3AF"));
            thumbExec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        final Drawable ic = getPackageManager().getApplicationIcon(it.pkgName);
                        if (ic != null) {
                            appIconCache.put(it.pkgName, ic);
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (key.equals(iv.getTag())) {
                                        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                                        iv.setImageDrawable(ic);
                                    }
                                }
                            });
                        }
                    } catch (Exception ignored) {}
                }
            });
            return;
        }

        if (it.isPc && it.isImage) {
            Bitmap cached = thumbCache.get(key);
            if (cached != null && !cached.isRecycled()) {
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(cached);
                return;
            }
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageDrawable(sfIcon("image", 20, "#787F90"));
            thumbExec.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap bmp = TalqaHubData.fetchPcThumb(TalqaHubActivity.this, it.path, Math.max(180, reqPx));
                    if (bmp != null) {
                        thumbCache.put(key, bmp);
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (key.equals(iv.getTag())) {
                                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                    iv.setImageBitmap(bmp);
                                }
                            }
                        });
                    }
                }
            });
            return;
        }

        if (!it.isPc && (it.isImage || it.isVideo)) {
            Bitmap cached = thumbCache.get(key);
            if (cached != null && !cached.isRecycled()) {
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(cached);
                return;
            }
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setImageDrawable(sfIcon(it.isVideo ? "video" : "image", 20, "#787F90"));
            thumbExec.execute(new Runnable() {
                @Override public void run() {
                    final Bitmap bmp = TalqaHubData.decodeThumb(it.path, it.isVideo, reqPx);
                    if (bmp != null) {
                        thumbCache.put(key, bmp);
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (key.equals(iv.getTag())) {
                                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                    iv.setImageBitmap(bmp);
                                }
                            }
                        });
                    }
                }
            });
            return;
        }

        iv.setScaleType(ImageView.ScaleType.CENTER);
        if (it.isDir) {
            int fGridDp = (viewMode == VIEW_COMPACT) ? 54 : (viewMode == VIEW_LARGE ? 96 : 72);
            iv.setImageDrawable(viewMode != VIEW_LIST
                    ? MacFileArtDrawable.folderGrid(TalqaHubActivity.this, fGridDp, pal.dark)
                    : MacFileArtDrawable.folderList(TalqaHubActivity.this, 28, pal.dark));
        } else if (!it.isImage && !it.isVideo) {
            int dGridDp = (viewMode == VIEW_COMPACT) ? 46 : (viewMode == VIEW_LARGE ? 76 : 58);
            iv.setImageDrawable(viewMode != VIEW_LIST
                    ? MacFileArtDrawable.docGrid(TalqaHubActivity.this, it.name, dGridDp, pal.dark)
                    : MacFileArtDrawable.docList(TalqaHubActivity.this, it.name, 30, pal.dark));
        } else {
            iv.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, it.isVideo ? "video" : "image", 20, pal.muted));
        }
    }

    private String formatFolderCount(TalqaHubData.FileItem it) {
        if (it.itemCount < 0) return t("Folder", "\u0645\u062c\u0644\u062f");
        if (it.itemCount == 0) return t("Empty", "\u0641\u0627\u0631\u063a");
        if (it.dirCount == it.itemCount) {
            return it.itemCount + " " + (it.itemCount == 1 ? t("folder", "\u0645\u062c\u0644\u062f") : t("folders", "\u0645\u062c\u0644\u062f\u0627\u062a"));
        }
        if (it.photoCount == it.itemCount) {
            return it.itemCount + " " + (it.itemCount == 1 ? t("photo", "\u0635\u0648\u0631\u0629") : t("photos", "\u0635\u0648\u0631"));
        }
        if (it.videoCount == it.itemCount) {
            return it.itemCount + " " + (it.itemCount == 1 ? t("video", "\u0641\u064a\u062f\u064a\u0648") : t("videos", "\u0641\u064a\u062f\u064a\u0648\u0647\u0627\u062a"));
        }
        if (it.audioCount == it.itemCount) {
            return it.itemCount + " " + t("audio", "\u0635\u0648\u062a\u064a\u0627\u062a");
        }
        return it.itemCount + " " + (it.itemCount == 1 ? t("item", "\u0639\u0646\u0635\u0631") : t("items", "\u0639\u0646\u0635\u0631"));
    }

    private static class DisplayRow {
        static final int TYPE_HEADER = 0;
        static final int TYPE_LIST = 1;
        static final int TYPE_GRID = 2;
        int type;
        String title;
        int count;
        int dotColor;
        TalqaHubData.FileItem single;
        List<TalqaHubData.FileItem> rowItems;
        int cols;
    }

    private static String docGroupFor(TalqaHubData.FileItem it) {
        String e = it.ext != null ? it.ext.toLowerCase(Locale.US) : "";
        if (".pdf".equals(e)) return "pdf";
        if (".doc".equals(e) || ".docx".equals(e) || ".txt".equals(e) || ".rtf".equals(e) || ".md".equals(e) || ".log".equals(e)) return "word";
        if (".xls".equals(e) || ".xlsx".equals(e) || ".csv".equals(e)) return "excel";
        if (".ppt".equals(e) || ".pptx".equals(e)) return "ppt";
        if (".xml".equals(e) || ".json".equals(e) || ".html".equals(e) || ".htm".equals(e) || ".js".equals(e) || ".ts".equals(e) || ".css".equals(e) || ".java".equals(e) || ".py".equals(e)) return "code";
        if (it.isAudio || ".mp3".equals(e) || ".m4a".equals(e) || ".wav".equals(e) || ".ogg".equals(e) || ".flac".equals(e) || ".aac".equals(e) || ".opus".equals(e)) return "audio";
        if (".zip".equals(e) || ".rar".equals(e) || ".7z".equals(e) || ".tar".equals(e) || ".gz".equals(e)) return "zip";
        return "other";
    }

    private void appendSectionRows(String headerTitle, int dotColor, boolean withHeader, List<TalqaHubData.FileItem> list, int cols) {
        if (list.isEmpty()) return;
        if (withHeader) {
            DisplayRow hdr = new DisplayRow();
            hdr.type = DisplayRow.TYPE_HEADER;
            hdr.title = headerTitle;
            hdr.count = list.size();
            hdr.dotColor = dotColor;
            displayRows.add(hdr);
        }
        if (viewMode == VIEW_LIST) {
            for (TalqaHubData.FileItem it : list) {
                DisplayRow r = new DisplayRow();
                r.type = DisplayRow.TYPE_LIST;
                r.single = it;
                displayRows.add(r);
            }
        } else {
            for (int i = 0; i < list.size(); i += cols) {
                DisplayRow r = new DisplayRow();
                r.type = DisplayRow.TYPE_GRID;
                r.cols = cols;
                r.rowItems = new ArrayList<>(list.subList(i, Math.min(list.size(), i + cols)));
                displayRows.add(r);
            }
        }
    }

    private void rebuildDisplayRows() {
        displayRows.clear();
        if (shownItems.isEmpty()) return;
        int cols = (viewMode == VIEW_COMPACT) ? 4 : (viewMode == VIEW_LARGE ? 2 : 3);
        if (SEC_DOCS.equals(currentSection) && "all".equals(subFilter)) {
            String[] keys = { "pdf", "word", "excel", "ppt", "code", "audio", "zip", "other" };
            String[] titles = {
                    "PDF",
                    t("Word / Text", "Word / \u0646\u0635\u0648\u0635"),
                    "Excel",
                    "PowerPoint",
                    t("Code / XML", "\u0645\u0644\u0641\u0627\u062a \u0643\u0648\u062f"),
                    t("Audio", "\u0635\u0648\u062a\u064a\u0627\u062a"),
                    t("Archives", "\u0645\u0644\u0641\u0627\u062a \u0645\u0636\u063a\u0648\u0637\u0629"),
                    t("Other", "\u0623\u062e\u0631\u0649")
            };
            String[] colors = { "#EF4444", "#3B82F6", "#EC4899", "#F97316", "#06B6D4", "#8B5CF6", "#F59E0B", "#8F90A0" };
            for (int g = 0; g < keys.length; g++) {
                List<TalqaHubData.FileItem> bucket = new ArrayList<>();
                for (TalqaHubData.FileItem it : shownItems) {
                    if (keys[g].equals(docGroupFor(it))) bucket.add(it);
                }
                appendSectionRows(titles[g], Color.parseColor(colors[g]), true, bucket, cols);
            }
            return;
        }
        List<TalqaHubData.FileItem> dirs = new ArrayList<>();
        List<TalqaHubData.FileItem> files = new ArrayList<>();
        for (TalqaHubData.FileItem it : shownItems) {
            if (it.isDir) dirs.add(it);
            else files.add(it);
        }
        boolean showHeaders = !dirs.isEmpty() && !files.isEmpty();
        appendSectionRows(t("Folders", "\u0627\u0644\u0645\u062c\u0644\u062f\u0627\u062a"), pal.accentBg, showHeaders, dirs, cols);
        appendSectionRows(t("Files", "\u0627\u0644\u0645\u0644\u0641\u0627\u062a"), pal.muted, showHeaders, files, cols);
    }

    private static class ItemHolder {
        FrameLayout thumbBox;
        ImageView iv;
        ImageView videoBadge;
        ImageView selCheck;
        TextView nameTv;
        TextView metaTv;
        TextView timeTv;
        ImageView chev;
    }

    private static class HeaderHolder {
        View dot;
        TextView title;
        TextView cnt;
    }

    private class FileItemAdapter extends BaseAdapter {
        @Override public int getCount() { return displayRows.size(); }
        @Override public DisplayRow getItem(int pos) { return displayRows.get(pos); }
        @Override public long getItemId(int pos) { return pos; }
        @Override public int getViewTypeCount() { return 3; }
        @Override public int getItemViewType(int pos) { return displayRows.get(pos).type; }
        @Override public boolean isEnabled(int pos) { return displayRows.get(pos).type != DisplayRow.TYPE_HEADER; }

        private LinearLayout createGridCardSlot(int thumbHdp, float nameSp, float metaSp) {
            ItemHolder h = new ItemHolder();
            LinearLayout card = new LinearLayout(TalqaHubActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.TRANSPARENT, 14), pal.ripple));
            card.setPadding(dp(4), dp(4), dp(4), dp(6));

            h.thumbBox = new FrameLayout(TalqaHubActivity.this);
            h.iv = new ImageView(TalqaHubActivity.this);
            h.thumbBox.addView(h.iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            h.videoBadge = new ImageView(TalqaHubActivity.this);
            h.videoBadge.setImageDrawable(sfIcon("video", 13, "#FFFFFF"));
            h.videoBadge.setPadding(dp(4), dp(3), dp(4), dp(3));
            h.videoBadge.setBackground(makeCard("#A6000000", 7));
            FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(dp(22), dp(19), Gravity.BOTTOM | Gravity.END);
            vlp.bottomMargin = dp(4); vlp.setMarginEnd(dp(4));
            h.thumbBox.addView(h.videoBadge, vlp);

            h.selCheck = new ImageView(TalqaHubActivity.this);
            h.selCheck.setScaleType(ImageView.ScaleType.CENTER);
            h.selCheck.setVisibility(View.GONE);
            FrameLayout.LayoutParams sclp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP | Gravity.END);
            sclp.topMargin = dp(5); sclp.setMarginEnd(dp(5));
            h.thumbBox.addView(h.selCheck, sclp);

            card.addView(h.thumbBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(thumbHdp)));

            h.nameTv = new TextView(TalqaHubActivity.this);
            h.nameTv.setTextColor(pal.textStrong);
            h.nameTv.setTextSize(nameSp);
            h.nameTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
            h.nameTv.setSingleLine(true);
            h.nameTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(6);
            card.addView(h.nameTv, nlp);

            h.metaTv = new TextView(TalqaHubActivity.this);
            h.metaTv.setTextColor(pal.muted);
            h.metaTv.setTextSize(metaSp);
            h.metaTv.setSingleLine(true);
            h.metaTv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(h.metaTv);

            h.timeTv = new TextView(TalqaHubActivity.this);
            h.timeTv.setTextColor(pal.muted);
            h.timeTv.setTextSize(Math.max(8.5f, metaSp - 0.5f));
            h.timeTv.setSingleLine(true);
            h.timeTv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(h.timeTv);

            card.setTag(h);
            return card;
        }

        private void applySelCheckBadge(ImageView badge, boolean isSel) {
            if (badge == null) return;
            if (!selectionMode) {
                badge.setVisibility(View.GONE);
                return;
            }
            badge.setVisibility(View.VISIBLE);
            if (isSel) {
                badge.setBackground(TalqaTheme.card(TalqaHubActivity.this, pal.accentBg, 99));
                badge.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, "check", 12, Color.WHITE));
            } else {
                badge.setBackground(TalqaTheme.strokeCard(TalqaHubActivity.this,
                        pal.dark ? Color.parseColor("#66000000") : Color.parseColor("#B3FFFFFF"), pal.muted, 99));
                badge.setImageDrawable(null);
            }
        }

        private void bindGridCard(LinearLayout card, final TalqaHubData.FileItem it) {
            ItemHolder h = (ItemHolder) card.getTag();
            boolean isSel = selectedPaths.contains(it.path);
            boolean isMedia = it.isImage || it.isVideo;
            card.setBackground(isSel
                    ? TalqaTheme.calmActivePill(TalqaHubActivity.this, pal, 14)
                    : TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.TRANSPARENT, 14), pal.ripple));
            applySelCheckBadge(h.selCheck, isSel);
            if (isMedia) {
                h.thumbBox.setBackground(TalqaTheme.card(TalqaHubActivity.this, pal.thumbBg, 14));
                if (Build.VERSION.SDK_INT >= 21) {
                    h.thumbBox.setClipToOutline(true);
                    h.thumbBox.setElevation(dp(3));
                }
                h.nameTv.setGravity(Gravity.START);
                h.metaTv.setGravity(Gravity.START);
            } else {
                h.thumbBox.setBackground(null);
                if (Build.VERSION.SDK_INT >= 21) {
                    h.thumbBox.setClipToOutline(false);
                    h.thumbBox.setElevation(0f);
                }
                h.nameTv.setGravity(Gravity.CENTER_HORIZONTAL);
                h.metaTv.setGravity(Gravity.CENTER_HORIZONTAL);
            }
            int reqPx = dp(viewMode == VIEW_LARGE ? 200 : (viewMode == VIEW_COMPACT ? 86 : 120));
            bindThumbAsync(h.iv, it, reqPx);
            h.videoBadge.setVisibility(it.isVideo ? View.VISIBLE : View.GONE);
            h.nameTv.setText(it.name);
            if (h.timeTv != null) {
                h.timeTv.setGravity(isMedia ? Gravity.START : Gravity.CENTER_HORIZONTAL);
            }
            String dt = TalqaHubData.fmtDateTime(it.mtime, isAr(), viewMode == VIEW_COMPACT);
            if (it.isDir) {
                h.metaTv.setText(formatFolderCount(it));
                if (h.timeTv != null) {
                    if (!dt.isEmpty()) {
                        h.timeTv.setText(dt);
                        h.timeTv.setVisibility(View.VISIBLE);
                    } else {
                        h.timeTv.setVisibility(View.GONE);
                    }
                }
            } else {
                h.metaTv.setText(TalqaHubData.fmtBytes(it.size));
                if (h.timeTv != null) {
                    if (!dt.isEmpty()) {
                        h.timeTv.setText(dt);
                        h.timeTv.setVisibility(View.VISIBLE);
                    } else {
                        h.timeTv.setVisibility(View.GONE);
                    }
                }
            }
            card.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (selectionMode) toggleSelectItem(it);
                    else showItemActionDialog(it);
                }
            });
            card.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    try { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
                    startDragSelect(it);
                    return true;
                }
            });
        }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            DisplayRow dr = displayRows.get(pos);
            if (dr.type == DisplayRow.TYPE_HEADER) {
                LinearLayout hdr;
                HeaderHolder hh;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof HeaderHolder) {
                    hdr = (LinearLayout) convertView;
                    hh = (HeaderHolder) hdr.getTag();
                } else {
                    hh = new HeaderHolder();
                    hdr = new LinearLayout(TalqaHubActivity.this);
                    hdr.setOrientation(LinearLayout.HORIZONTAL);
                    hdr.setGravity(Gravity.CENTER_VERTICAL);
                    hdr.setPadding(dp(4), dp(10), dp(4), dp(6));

                    hh.dot = new View(TalqaHubActivity.this);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
                    dlp.setMarginEnd(dp(8));
                    hdr.addView(hh.dot, dlp);

                    hh.title = new TextView(TalqaHubActivity.this);
                    hh.title.setTextColor(pal.textStrong);
                    hh.title.setTextSize(13f);
                    hh.title.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    hdr.addView(hh.title);

                    hh.cnt = new TextView(TalqaHubActivity.this);
                    hh.cnt.setTextColor(pal.muted);
                    hh.cnt.setTextSize(11f);
                    hh.cnt.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                    hh.cnt.setPadding(dp(7), dp(1), dp(7), dp(1));
                    hh.cnt.setBackground(TalqaTheme.surfacePill(TalqaHubActivity.this, pal, 99));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.setMarginStart(dp(7));
                    hdr.addView(hh.cnt, clp);
                    hdr.setTag(hh);
                }
                hh.dot.setBackground(TalqaTheme.card(TalqaHubActivity.this, dr.dotColor, 99));
                hh.title.setText(dr.title);
                hh.cnt.setText(String.valueOf(dr.count));
                return hdr;
            }

            if (dr.type == DisplayRow.TYPE_GRID) {
                int cols = dr.cols > 0 ? dr.cols : 3;
                int thumbH = (cols == 4) ? 70 : (cols == 2 ? 150 : 96);
                float nSp = (cols == 4) ? 10.5f : (cols == 2 ? 12.5f : 11.5f);
                float mSp = (cols == 4) ? 9.5f : 10f;
                int gap = dp(cols == 4 ? 6 : (cols == 2 ? 12 : 8));
                LinearLayout rowWrap;
                if (convertView instanceof LinearLayout && Integer.valueOf(cols * 1000 + thumbH).equals(convertView.getTag())) {
                    rowWrap = (LinearLayout) convertView;
                } else {
                    rowWrap = new LinearLayout(TalqaHubActivity.this);
                    rowWrap.setOrientation(LinearLayout.HORIZONTAL);
                    rowWrap.setPadding(0, dp(2), 0, dp(8));
                    for (int c = 0; c < cols; c++) {
                        LinearLayout slot = createGridCardSlot(thumbH, nSp, mSp);
                        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        if (c < cols - 1) slp.setMarginEnd(gap);
                        rowWrap.addView(slot, slp);
                    }
                    rowWrap.setTag(Integer.valueOf(cols * 1000 + thumbH));
                }
                for (int c = 0; c < cols; c++) {
                    LinearLayout slot = (LinearLayout) rowWrap.getChildAt(c);
                    if (dr.rowItems != null && c < dr.rowItems.size()) {
                        slot.setVisibility(View.VISIBLE);
                        bindGridCard(slot, dr.rowItems.get(c));
                    } else {
                        slot.setVisibility(View.INVISIBLE);
                        slot.setOnClickListener(null);
                        slot.setOnLongClickListener(null);
                    }
                }
                return rowWrap;
            }

            final TalqaHubData.FileItem it = dr.single;
            final boolean isMedia = it.isImage || it.isVideo;
            final boolean isApp = it.pkgName != null && !it.pkgName.isEmpty();
            ItemHolder h;
            LinearLayout row;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof ItemHolder) {
                row = (LinearLayout) convertView;
                h = (ItemHolder) row.getTag();
            } else {
                h = new ItemHolder();
                row = new LinearLayout(TalqaHubActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                row.setBackground(TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.TRANSPARENT, 11), pal.ripple));

                h.selCheck = new ImageView(TalqaHubActivity.this);
                h.selCheck.setScaleType(ImageView.ScaleType.CENTER);
                h.selCheck.setVisibility(View.GONE);
                LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(dp(20), dp(20));
                sclp.setMarginEnd(dp(10));
                row.addView(h.selCheck, sclp);

                h.thumbBox = new FrameLayout(TalqaHubActivity.this);
                h.iv = new ImageView(TalqaHubActivity.this);
                h.thumbBox.addView(h.iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(38), dp(38));
                ilp.setMarginEnd(dp(11));
                row.addView(h.thumbBox, ilp);

                LinearLayout col = new LinearLayout(TalqaHubActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);

                h.nameTv = new TextView(TalqaHubActivity.this);
                h.nameTv.setTextColor(pal.textStrong);
                h.nameTv.setTextSize(13.5f);
                h.nameTv.setTypeface(TalqaTheme.fontBold(TalqaHubActivity.this));
                h.nameTv.setSingleLine(true);
                h.nameTv.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(h.nameTv);

                h.metaTv = new TextView(TalqaHubActivity.this);
                h.metaTv.setTextColor(pal.muted);
                h.metaTv.setTextSize(11.5f);
                h.metaTv.setSingleLine(true);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mlp.topMargin = dp(2);
                col.addView(h.metaTv, mlp);

                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                h.chev = new ImageView(TalqaHubActivity.this);
                LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(dp(18), dp(18));
                chlp.setMarginStart(dp(6));
                row.addView(h.chev, chlp);
                row.setTag(h);
            }

            boolean isSel = selectedPaths.contains(it.path);
            row.setBackground(isSel
                    ? TalqaTheme.calmActivePill(TalqaHubActivity.this, pal, 11)
                    : TalqaTheme.ripple(TalqaTheme.card(TalqaHubActivity.this, Color.TRANSPARENT, 11), pal.ripple));
            applySelCheckBadge(h.selCheck, isSel);
            if (isMedia) {
                h.thumbBox.setBackground(TalqaTheme.card(TalqaHubActivity.this, pal.thumbBg, 9));
                if (Build.VERSION.SDK_INT >= 21) h.thumbBox.setClipToOutline(true);
            } else {
                h.thumbBox.setBackground(null);
                if (Build.VERSION.SDK_INT >= 21) h.thumbBox.setClipToOutline(false);
            }

            bindThumbAsync(h.iv, it, dp(52));
            h.nameTv.setText(it.name);

            String mTxt;
            if (isApp) {
                String dt = TalqaHubData.fmtDateTime(it.mtime, isAr(), false);
                mTxt = it.appVersion + "  \u00b7  " + TalqaHubData.fmtBytes(it.size) + (dt.isEmpty() ? "" : ("  \u00b7  " + dt));
            } else if (it.isDir) {
                String cntPart = it.itemCount >= 0 ? formatFolderCount(it) : "";
                String dt = TalqaHubData.fmtDateTime(it.mtime, isAr(), false);
                if (!cntPart.isEmpty() && !dt.isEmpty()) mTxt = cntPart + "  \u00b7  " + dt;
                else if (!cntPart.isEmpty()) mTxt = cntPart;
                else mTxt = dt;
            } else {
                String dt = TalqaHubData.fmtDateTime(it.mtime, isAr(), false);
                mTxt = TalqaHubData.fmtBytes(it.size) + (dt.isEmpty() ? "" : ("  \u00b7  " + dt));
            }
            h.metaTv.setText(mTxt);
            h.chev.setImageDrawable(TalqaTheme.icon(TalqaHubActivity.this, it.isDir ? "chevron_right" : "dots", 16, pal.muted));
            h.chev.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (selectionMode) toggleSelectItem(it);
                    else if (it.isDir) showItemActionDialog(it);
                    else showPcActionSheet(it);
                }
            });

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (selectionMode) toggleSelectItem(it);
                    else showItemActionDialog(it);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    try { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
                    startDragSelect(it);
                    return true;
                }
            });
            return row;
        }
    }

    private class DragSelectListView extends ListView {
        private final int touchSlop;
        private float downX, downY, lastX, lastY;
        private boolean cancelSentToChildren = false;
        private int autoScrollDelta = 0;
        private boolean autoScrollRunning = false;

        DragSelectListView(android.content.Context ctx) {
            super(ctx);
            this.touchSlop = android.view.ViewConfiguration.get(ctx).getScaledTouchSlop();
        }

        public void onExternalDragStarted() {
            cancelSentToChildren = false;
        }

        private final Runnable autoScrollTask = new Runnable() {
            @Override public void run() {
                if (!dragSelecting || autoScrollDelta == 0) {
                    autoScrollRunning = false;
                    return;
                }
                scrollListBy(autoScrollDelta);
                applyDragHitAt(lastX, lastY);
                postOnAnimation(this);
            }
        };

        private TalqaHubData.FileItem findItemAt(float x, float y, boolean snapNearest) {
            View bestChild = null;
            DisplayRow bestDr = null;
            float bestRowDist = Float.MAX_VALUE;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int pos = getFirstVisiblePosition() + i;
                if (pos < 0 || pos >= displayRows.size()) continue;
                DisplayRow dr = displayRows.get(pos);
                if (dr.type == DisplayRow.TYPE_HEADER) continue;
                if (y >= child.getTop() && y <= child.getBottom()) {
                    bestChild = child;
                    bestDr = dr;
                    break;
                }
                if (snapNearest) {
                    float d = y < child.getTop() ? (child.getTop() - y) : (y - child.getBottom());
                    if (d < bestRowDist) {
                        bestRowDist = d;
                        bestChild = child;
                        bestDr = dr;
                    }
                }
            }
            if (bestChild == null || bestDr == null) return null;
            if (bestDr.type == DisplayRow.TYPE_LIST) return bestDr.single;
            if (bestDr.type == DisplayRow.TYPE_GRID && bestChild instanceof ViewGroup && bestDr.rowItems != null) {
                ViewGroup rowWrap = (ViewGroup) bestChild;
                float localX = x - bestChild.getLeft();
                int limit = Math.min(rowWrap.getChildCount(), bestDr.rowItems.size());
                int bestC = -1;
                float bestSlotDist = Float.MAX_VALUE;
                for (int c = 0; c < limit; c++) {
                    View slot = rowWrap.getChildAt(c);
                    if (slot.getVisibility() != View.VISIBLE) continue;
                    if (localX >= slot.getLeft() && localX <= slot.getRight()) {
                        return bestDr.rowItems.get(c);
                    }
                    if (snapNearest) {
                        float mid = (slot.getLeft() + slot.getRight()) * 0.5f;
                        float d = Math.abs(localX - mid);
                        if (d < bestSlotDist) {
                            bestSlotDist = d;
                            bestC = c;
                        }
                    }
                }
                if (bestC >= 0) return bestDr.rowItems.get(bestC);
            }
            return null;
        }

        private void applyDragHitAt(float x, float y) {
            TalqaHubData.FileItem hit = findItemAt(x, y, true);
            if (hit == null || hit.path == null) return;
            int idx = dragVisualOrder.indexOf(hit.path);
            if (idx < 0 || idx == dragLastIdx) return;
            applyDragRangeTo(idx);
            try {
                performHapticFeedback(Build.VERSION.SDK_INT >= 27
                        ? android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE
                        : android.view.HapticFeedbackConstants.CLOCK_TICK);
            } catch (Exception ignored) {}
        }

        private void stopAutoScroll() {
            autoScrollDelta = 0;
            autoScrollRunning = false;
            removeCallbacks(autoScrollTask);
        }

        private void updateAutoScroll(float y) {
            int h = getHeight();
            int edge = dp(64);
            if (h <= edge * 2) {
                stopAutoScroll();
                return;
            }
            if (y < edge) {
                float ratio = 1f - Math.max(0f, y) / (float) edge;
                autoScrollDelta = -Math.max(dp(4), Math.round(dp(16) * ratio));
            } else if (y > h - edge) {
                float ratio = 1f - Math.max(0f, h - y) / (float) edge;
                autoScrollDelta = Math.max(dp(4), Math.round(dp(16) * ratio));
            } else {
                stopAutoScroll();
                return;
            }
            if (!autoScrollRunning) {
                autoScrollRunning = true;
                postOnAnimation(autoScrollTask);
            }
        }

        @Override
        public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                lastX = downX;
                lastY = downY;
                dragSelecting = false;
                cancelSentToChildren = false;
                dragAnchorIdx = -1;
                dragLastIdx = -1;
                dragVisualOrder.clear();
                dragPreSelected.clear();
                stopAutoScroll();
                if (selectionMode && viewMode == VIEW_LIST && (downX < dp(56) || downX > getWidth() - dp(56))) {
                    if (expPullRefresh != null) expPullRefresh.requestDisallowInterceptTouchEvent(true);
                }
                return super.dispatchTouchEvent(ev);
            } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                lastX = ev.getX();
                lastY = ev.getY();
                if (!dragSelecting && selectionMode) {
                    float dx = lastX - downX;
                    float dy = lastY - downY;
                    boolean startGridHoriz = (viewMode != VIEW_LIST) && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.3f;
                    boolean inListCheckRail = (viewMode == VIEW_LIST) && (downX < dp(56) || downX > getWidth() - dp(56));
                    boolean startListRail = inListCheckRail && Math.abs(dy) > touchSlop && Math.abs(dy) > Math.abs(dx) * 1.2f;
                    if (startGridHoriz || startListRail) {
                        TalqaHubData.FileItem startIt = findItemAt(downX, downY, false);
                        if (startIt != null) startDragSelect(startIt);
                    }
                }
                if (dragSelecting) {
                    if (expPullRefresh != null) expPullRefresh.requestDisallowInterceptTouchEvent(true);
                    if (!cancelSentToChildren) {
                        android.view.MotionEvent cancelEv = android.view.MotionEvent.obtain(ev);
                        cancelEv.setAction(android.view.MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancelEv);
                        cancelEv.recycle();
                        cancelSentToChildren = true;
                    }
                    applyDragHitAt(lastX, lastY);
                    updateAutoScroll(lastY);
                    return true;
                }
                return super.dispatchTouchEvent(ev);
            } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                if (dragSelecting) {
                    stopAutoScroll();
                    dragSelecting = false;
                    dragAnchorIdx = -1;
                    dragLastIdx = -1;
                    dragVisualOrder.clear();
                    dragPreSelected.clear();
                    if (!cancelSentToChildren) {
                        android.view.MotionEvent cancelEv = android.view.MotionEvent.obtain(ev);
                        cancelEv.setAction(android.view.MotionEvent.ACTION_CANCEL);
                        super.dispatchTouchEvent(cancelEv);
                        cancelEv.recycle();
                        cancelSentToChildren = true;
                    }
                    if (selectedPaths.isEmpty()) exitSelectionMode();
                    return true;
                }
                return super.dispatchTouchEvent(ev);
            }
            return super.dispatchTouchEvent(ev);
        }
    }
}
