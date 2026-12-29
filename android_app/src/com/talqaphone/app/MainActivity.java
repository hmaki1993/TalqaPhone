package com.talqaphone.app;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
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

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_QR = 1001;
    private static final int REQ_CAM = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int REQ_STORAGE_LEGACY = 1004;
    public static volatile MainActivity activeInstance = null;

    private TalqaTheme.Palette pal;

    private boolean isAr() {
        return TalqaTheme.isAr(this);
    }

    private String t(String en, String ar) {
        return TalqaTheme.t(this, en, ar);
    }

    public static void notifyDisconnectedFromPc() {
        final MainActivity act = activeInstance;
        if (act != null) {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    act.applyRecentsExclusion(false);
                    act.refreshState();
                    Toast.makeText(act, act.t("Disconnected from PC", "تم قطع الاتصال بالكمبيوتر"), Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private LiveWifiView liveWifiView;
    private TextView statusTxt;
    private TextView infoPc;
    private TextView infoPhone;
    private LinearLayout permCard;
    private TextView permRowStorage;
    private TextView permRowBattery;
    private TextView permRowNotif;
    private TextView permRowCam;
    private TextView permRowOemBg;
    private TextView permBtn;
    private TextView scanBtn;
    private LinearLayout remotePcCard;
    private TextView reconnectBtn;
    private TextView disconnectBtn;
    private LinearLayout keepAliveCard;
    private TextView powerMgrBtn;
    private TextView freezeListBtn;
    private TextView overlayProtectBtn;
    private TextView keepScreenBtn;
    private TextView hintTxt;
    private LinearLayout updateCard;
    private TextView updVersionBadge;
    private TextView updDesc;
    private View updProgTrack;
    private View updProgFill;
    private TextView updInstallBtn;
    private TextView updLaterBtn;
    private String pendingUpdateUrl = "";
    private String pendingUpdateVer = "";
    private volatile boolean updateDownloading = false;
    private boolean pendingInstallPermRetry = false;
    private boolean launchingChild = false;
    private boolean pendingOemBgReturn = false;
    private boolean openedAsSettings = false;
    private TextView openAppBtn;

    private void openHubAndFinish() {
        startActivity(new Intent(this, TalqaHubActivity.class));
        overridePendingTransition(0, 0);
        finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pal = TalqaTheme.of(this);
        TalqaTheme.applyWindowBars(this, pal);
        TalqaTheme.applyLayoutDirection(this);

        boolean alreadyPaired = isPaired();
        applyRecentsExclusion(false);
        if (alreadyPaired) {
            startWifiService();
        }
        Intent in = getIntent();
        boolean openSettings = in != null && in.getBooleanExtra("open_settings", false);
        openedAsSettings = openSettings;
        boolean openUpdate = in != null && in.getBooleanExtra("open_update", false);
        boolean isScan = in != null && "scan_doc".equals(in.getStringExtra("action"));
        if (!openSettings && !openUpdate && !isScan && hasStoragePerm() && alreadyPaired) {
            openHubAndFinish();
            return;
        }
        buildUi(openSettings);
        handleUpdateIntent(in);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        boolean openSettings = intent != null && intent.getBooleanExtra("open_settings", false);
        boolean openUpdate = intent != null && intent.getBooleanExtra("open_update", false);
        boolean isScan = intent != null && "scan_doc".equals(intent.getStringExtra("action"));
        if (!openSettings && !openUpdate && !isScan && (isPaired() || hasStoragePerm())) {
            openHubAndFinish();
            return;
        }
        openedAsSettings = openSettings;
        handleUpdateIntent(intent);
    }

    @Override
    public void onBackPressed() {
        if (isTaskRoot() && !isFinishing()) {
            openHubAndFinish();
            return;
        }
        super.onBackPressed();
    }

    private String getAllowedPcApkUrl() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        String pcHost = prefs.getString("pc_host", "");
        int pcPort = prefs.getInt("pc_port", 8780);
        if (pcHost.isEmpty()) return "";
        return "http://" + pcHost + ":" + pcPort + "/download/TalqaPhone.apk";
    }

    private boolean isTrustedPcApkUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String allowed = getAllowedPcApkUrl();
        return !allowed.isEmpty() && allowed.equals(url.trim());
    }

    private void handleUpdateIntent(Intent intent) {
        if (intent == null) return;
        if ("scan_doc".equals(intent.getStringExtra("action"))) {
            SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            String pcHost = prefs.getString("pc_host", "");
            int pcPort = prefs.getInt("pc_port", 8780);
            String token = prefs.getString("token", "");
            if (!pcHost.isEmpty() && !token.isEmpty()) {
                launchingChild = true;
                Intent si = new Intent(this, ScanDocActivity.class);
                si.putExtra("scanId", intent.getStringExtra("scanId"));
                si.putExtra("pcHost", pcHost);
                si.putExtra("pcPort", pcPort);
                si.putExtra("token", token);
                startActivity(si);
            }
            return;
        }
        if (intent.getBooleanExtra("open_update", false)) {
            String ver = intent.getStringExtra("update_ver");
            String url = intent.getStringExtra("update_url");
            if (isTrustedPcApkUrl(url)) {
                showInAppUpdateCard(ver != null ? ver : "", url);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
        launchingChild = false;
        if (pendingOemBgReturn) {
            pendingOemBgReturn = false;
            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putBoolean("oem_bg_done", true).apply();
        }
        refreshState();
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        applyKeepScreenOn(prefs.getBoolean("keep_screen_on", false));
        if (isPaired()) {
            TalqaServerService.setStatusListener(new TalqaServerService.StatusListener() {
                @Override
                public void onLinkState(final int state, final String pcHost) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            applyLiveStatusUi(state);
                        }
                    });
                }
            });
            TalqaServerService.triggerFastReconnect();
        }
        if (pendingInstallPermRetry || prefs.getBoolean("pending_install_retry", false)) {
            pendingInstallPermRetry = false;
            String savedUrl = prefs.getString("pending_update_url", "");
            String savedVer = prefs.getString("pending_update_ver", "");
            prefs.edit().remove("pending_install_retry").apply();
            if (pendingUpdateUrl.isEmpty() && isTrustedPcApkUrl(savedUrl)) {
                showInAppUpdateCard(savedVer, savedUrl);
            }
            if ((Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) && isTrustedPcApkUrl(pendingUpdateUrl)) {
                startInAppApkDownload();
            }
        } else if (isPaired() && updateCard.getVisibility() != View.VISIBLE) {
            checkPcUpdateInForeground();
        }
        if (isPaired() && prefs.getString("pc_mac", "").isEmpty()) {
            fetchPcMacAsync();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && isPaired()) {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    android.content.ClipData cd = cm.getPrimaryClip();
                    if (cd != null && cd.getItemCount() > 0) {
                        android.content.ClipData.Item item = cd.getItemAt(0);
                        if (item.getUri() == null) {
                            CharSequence cs = item.getText();
                            if (cs != null) {
                                String txt = cs.toString();
                                if (!txt.isEmpty() && !txt.startsWith("content://") && !txt.equals(TalqaServerService.lastReceivedPcClip) && !txt.equals(TalqaServerService.lastSentClipToPc)) {
                                    TalqaServerService.pushTextToPcAsync(this, txt, false);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        TalqaServerService.setStatusListener(null);
        if (activeInstance == this) activeInstance = null;
    }

    private void applyLiveStatusUi(int state) {
        if (!isPaired() || !hasAllRequiredPermissions()) return;
        if (state == TalqaLinkManager.STATE_CONNECTED) {
            statusTxt.setText(t("Connected", "متصل"));
            if (liveWifiView != null) liveWifiView.setState(true, false, TalqaTheme.readWifiSignalLevel(this));
        } else if (state == TalqaLinkManager.STATE_NO_WIFI) {
            statusTxt.setText(t("Offline \u00b7 No Signal", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644 \u00b7 \u0644\u0627 \u062a\u0648\u062c\u062f \u0625\u0634\u0627\u0631\u0629"));
            if (liveWifiView != null) liveWifiView.setState(false, false, 1);
        } else {
            statusTxt.setText(t("Offline", "\u063a\u064a\u0631 \u0645\u062a\u0635\u0644"));
            if (liveWifiView != null) liveWifiView.setState(false, false, 1);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
    }

    private boolean isPaired() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (!prefs.getBoolean("paired_ok", false)) return false;
        return !prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty();
    }

    private void applyRecentsExclusion(boolean exclude) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) {
                    task.setExcludeFromRecents(exclude);
                }
            }
        } catch (Exception ignored) {}
    }

    private boolean hasStoragePerm() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasBatteryPerm() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return true;
        }
    }

    private boolean hasNotifPerm() {
        return true;
    }

    private boolean hasCameraPerm() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean needsOemBgStep() {
        String m = (Build.MANUFACTURER != null ? Build.MANUFACTURER : "").toLowerCase(Locale.US);
        return m.contains("infinix") || m.contains("tecno") || m.contains("itel")
                || m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
                || m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
                || m.contains("vivo") || m.contains("huawei") || m.contains("honor");
    }

    private boolean hasOemBgPerm() {
        if (!needsOemBgStep()) return true;
        return getSharedPreferences("talqa_phone", MODE_PRIVATE).getBoolean("oem_bg_done", false);
    }

    private boolean hasAllRequiredPermissions() {
        return hasStoragePerm() && hasBatteryPerm() && hasNotifPerm() && hasCameraPerm() && hasOemBgPerm();
    }

    private void buildUi(boolean asSettings) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(pal.bg);
        scroll.setFillViewport(true);

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(pal.bg);
        final int baseL = dp(18), baseT = dp(16), baseR = dp(18), baseB = dp(28);
        root.setPadding(baseL, baseT + dp(28), baseR, baseB);
        if (Build.VERSION.SDK_INT >= 20) {
            scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int top = insets.getSystemWindowInsetTop();
                    int bot = insets.getSystemWindowInsetBottom();
                    root.setPadding(baseL, baseT + top, baseR, baseB + bot);
                    return insets;
                }
            });
        }

        // Clean borderless header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hdrLp.bottomMargin = dp(18);

        if (asSettings) {
            ImageView backBtn = new ImageView(this);
            backBtn.setImageDrawable(TalqaTheme.icon(this, "back", 17, pal.textStrong));
            backBtn.setScaleType(ImageView.ScaleType.CENTER);
            backBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 99), pal.ripple));
            backBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (isTaskRoot()) openHubAndFinish();
                    else finish();
                }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
            blp.setMarginEnd(dp(12));
            header.addView(backBtn, blp);
        }

        if (asSettings) {
            TextView brand = new TextView(this);
            brand.setText(t("Settings", "\u0627\u0644\u0625\u0639\u062f\u0627\u062f\u0627\u062a"));
            brand.setTextColor(pal.textStrong);
            brand.setTextSize(20f);
            brand.setLetterSpacing(-0.025f);
            brand.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            header.addView(brand, bp);
        } else {
            FrameLayout brandWrap = new FrameLayout(this);
            ImageView brandLogo = TalqaTheme.createBrandLogoView(this, pal, 27);
            FrameLayout.LayoutParams blLp = new FrameLayout.LayoutParams(
                    brandLogo.getLayoutParams() != null ? brandLogo.getLayoutParams().width : ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(27), Gravity.START | Gravity.CENTER_VERTICAL);
            brandWrap.addView(brandLogo, blLp);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            header.addView(brandWrap, bp);
        }

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(12), dp(6), dp(12), dp(6));
        pill.setBackground(TalqaTheme.surfacePill(this, pal, 99));

        liveWifiView = new LiveWifiView(this);
        liveWifiView.setColors(pal.accentBg, pal.warn, pal.muted);
        liveWifiView.setState(false, true, 3);
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(dp(17), dp(17));
        dpLp.setMarginEnd(dp(7));
        pill.addView(liveWifiView, dpLp);

        statusTxt = new TextView(this);
        statusTxt.setText("Wi-Fi");
        statusTxt.setTextColor(pal.text);
        statusTxt.setTextSize(12.5f);
        statusTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        pill.addView(statusTxt);

        header.addView(pill);
        root.addView(header, hdrLp);

        // Software Update Card (Borderless)
        updateCard = new LinearLayout(this);
        updateCard.setOrientation(LinearLayout.VERTICAL);
        updateCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        updateCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        updateCard.setVisibility(View.GONE);
        LinearLayout.LayoutParams ucp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ucp.bottomMargin = dp(16);

        LinearLayout updHead = new LinearLayout(this);
        updHead.setOrientation(LinearLayout.HORIZONTAL);
        updHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView updTitle = new TextView(this);
        updTitle.setText(t("Software Update", "تحديث التطبيق"));
        updTitle.setTextColor(pal.textStrong);
        updTitle.setTextSize(16f);
        updTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        updHead.addView(updTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        updVersionBadge = new TextView(this);
        updVersionBadge.setText("v1.0");
        updVersionBadge.setTextColor(pal.textStrong);
        updVersionBadge.setTextSize(11.5f);
        updVersionBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        updVersionBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        updVersionBadge.setBackground(TalqaTheme.surfacePill(this, pal, 99));
        updHead.addView(updVersionBadge);
        updateCard.addView(updHead);

        updDesc = new TextView(this);
        updDesc.setText(t("A newer version of TalqaPhone is ready to download and install.", "يتوفر إصدار أحدث من TalqaPhone جاهز للتنزيل والتثبيت."));
        updDesc.setTextColor(pal.muted);
        updDesc.setTextSize(12.5f);
        LinearLayout.LayoutParams udp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        udp.topMargin = dp(6);
        udp.bottomMargin = dp(12);
        updateCard.addView(updDesc, udp);

        FrameLayout progWrap = new FrameLayout(this);
        updProgTrack = new View(this);
        updProgTrack.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        progWrap.addView(updProgTrack, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));
        updProgFill = new View(this);
        updProgFill.setBackground(TalqaTheme.card(this, pal.accentBg, 99));
        progWrap.addView(updProgFill, new FrameLayout.LayoutParams(0, dp(5)));
        progWrap.setVisibility(View.GONE);
        progWrap.setTag("updProgWrap");
        LinearLayout.LayoutParams pwp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        pwp.bottomMargin = dp(12);
        updateCard.addView(progWrap, pwp);

        LinearLayout updActions = new LinearLayout(this);
        updActions.setOrientation(LinearLayout.HORIZONTAL);
        updActions.setGravity(Gravity.CENTER_VERTICAL);

        updInstallBtn = new TextView(this);
        updInstallBtn.setText(t("Download & Install", "تنزيل وتثبيت"));
        updInstallBtn.setTextColor(pal.accentText);
        updInstallBtn.setTextSize(13.5f);
        updInstallBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        updInstallBtn.setGravity(Gravity.CENTER);
        updInstallBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        updInstallBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 12), pal.ripple));
        updInstallBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { startInAppApkDownload(); }
        });
        LinearLayout.LayoutParams ibp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ibp.setMarginEnd(dp(8));
        updActions.addView(updInstallBtn, ibp);

        updLaterBtn = new TextView(this);
        updLaterBtn.setText(t("Later", "لاحقاً"));
        updLaterBtn.setTextColor(pal.muted);
        updLaterBtn.setTextSize(13f);
        updLaterBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        updLaterBtn.setGravity(Gravity.CENTER);
        updLaterBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        updLaterBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 12), pal.ripple));
        updLaterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!updateDownloading) {
                    updateCard.setVisibility(View.GONE);
                    if (!openedAsSettings && isPaired()) {
                        openHubAndFinish();
                    }
                }
            }
        });
        updActions.addView(updLaterBtn);
        updateCard.addView(updActions);
        root.addView(updateCard, ucp);

        // Permission checklist card (Borderless)
        permCard = new LinearLayout(this);
        permCard.setOrientation(LinearLayout.VERTICAL);
        permCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        permCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams pcp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcp.bottomMargin = dp(16);

        TextView permTitle = new TextView(this);
        permTitle.setText(t("Required Permissions", "الأذونات المطلوبة"));
        permTitle.setTextColor(pal.textStrong);
        permTitle.setTextSize(15f);
        permTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        permCard.addView(permTitle);

        TextView permDesc = new TextView(this);
        permDesc.setText(t("Grant these permissions once to unlock PC connection:", "فعّل هذه الأذونات مرة واحدة لتشغيل الاتصال بالكمبيوتر:"));
        permDesc.setTextColor(pal.muted);
        permDesc.setTextSize(12.5f);
        LinearLayout.LayoutParams pdp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pdp.topMargin = dp(4);
        pdp.bottomMargin = dp(10);
        permCard.addView(permDesc, pdp);

        permRowStorage = makePermRow();
        permRowBattery = makePermRow();
        permRowNotif = makePermRow();
        permRowCam = makePermRow();
        permRowOemBg = makePermRow();
        permCard.addView(permRowStorage);
        permCard.addView(permRowBattery);
        permCard.addView(permRowCam);
        if (needsOemBgStep()) permCard.addView(permRowOemBg);

        permBtn = new TextView(this);
        permBtn.setText(t("Grant Storage Access", "منح صلاحية الملفات"));
        permBtn.setTextColor(pal.accentText);
        permBtn.setTextSize(13.5f);
        permBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        permBtn.setGravity(Gravity.CENTER);
        permBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        permBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 14), pal.ripple));
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbp.topMargin = dp(12);
        permBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { requestNextMissingPermission(); }
        });
        permCard.addView(permBtn, pbp);
        root.addView(permCard, pcp);

        // Connection Status Card (Clean grouped rows matching Hub style)
        LinearLayout infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackground(TalqaTheme.card(this, pal.card, 18));
        infoCard.setPadding(dp(16), dp(6), dp(16), dp(6));
        LinearLayout.LayoutParams icp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        icp.bottomMargin = dp(16);

        // Row 1: PC
        LinearLayout pcInfoRow = new LinearLayout(this);
        pcInfoRow.setOrientation(LinearLayout.HORIZONTAL);
        pcInfoRow.setGravity(Gravity.CENTER_VERTICAL);
        pcInfoRow.setPadding(0, dp(10), 0, dp(10));
        ImageView pcIco = new ImageView(this);
        pcIco.setImageDrawable(TalqaTheme.icon(this, "display", 20, pal.accentText));
        pcIco.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams pilp = new LinearLayout.LayoutParams(dp(26), dp(26));
        pilp.setMarginEnd(dp(12));
        pcInfoRow.addView(pcIco, pilp);

        infoPc = new TextView(this);
        infoPc.setTextColor(pal.textStrong);
        infoPc.setTextSize(14.5f);
        infoPc.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        infoPc.setSingleLine(true);
        infoPc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pcInfoRow.addView(infoPc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(pcInfoRow);

        View div1 = new View(this);
        div1.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams d1lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        d1lp.setMarginStart(dp(38));
        infoCard.addView(div1, d1lp);

        // Row 2: Phone
        LinearLayout phInfoRow = new LinearLayout(this);
        phInfoRow.setOrientation(LinearLayout.HORIZONTAL);
        phInfoRow.setGravity(Gravity.CENTER_VERTICAL);
        phInfoRow.setPadding(0, dp(10), 0, dp(10));
        ImageView phIco = new ImageView(this);
        phIco.setImageDrawable(TalqaTheme.icon(this, "phone", 20, pal.textSoft));
        phIco.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams phlp = new LinearLayout.LayoutParams(dp(26), dp(26));
        phlp.setMarginEnd(dp(12));
        phInfoRow.addView(phIco, phlp);

        infoPhone = new TextView(this);
        infoPhone.setTextColor(pal.textSoft);
        infoPhone.setTextSize(13.5f);
        infoPhone.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        infoPhone.setSingleLine(true);
        infoPhone.setEllipsize(android.text.TextUtils.TruncateAt.END);
        phInfoRow.addView(infoPhone, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(phInfoRow);

        View div2 = new View(this);
        div2.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams d2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        d2lp.setMarginStart(dp(38));
        infoCard.addView(div2, d2lp);

        // Row 3: Auto-Connect on Wi-Fi
        LinearLayout acRow = new LinearLayout(this);
        acRow.setOrientation(LinearLayout.HORIZONTAL);
        acRow.setGravity(Gravity.CENTER_VERTICAL);
        acRow.setPadding(0, dp(10), 0, dp(10));
        ImageView acIco = new ImageView(this);
        acIco.setImageDrawable(TalqaTheme.icon(this, "bolt", 20, pal.accentText));
        acIco.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(dp(26), dp(26));
        aclp.setMarginEnd(dp(12));
        acRow.addView(acIco, aclp);

        TextView acTitle = new TextView(this);
        acTitle.setText(t("Auto-Connect on Wi-Fi", "\u0627\u062a\u0635\u0627\u0644 \u062a\u0644\u0642\u0627\u0626\u064a \u0639\u0628\u0631 \u0627\u0644\u0648\u0627\u064a \u0641\u0627\u064a"));
        acTitle.setTextColor(pal.textStrong);
        acTitle.setTextSize(13.5f);
        acTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        acRow.addView(acTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView acState = new TextView(this);
        acState.setText(t("Active", "\u0645\u0641\u0639\u0651\u0644"));
        acState.setTextColor(pal.textSoft);
        acState.setTextSize(12f);
        acRow.addView(acState);
        infoCard.addView(acRow);

        View div3 = new View(this);
        div3.setBackgroundColor(pal.line);
        LinearLayout.LayoutParams d3lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        d3lp.setMarginStart(dp(38));
        infoCard.addView(div3, d3lp);

        // Row 4: Hide Shade Notification shortcut
        LinearLayout notifRow = new LinearLayout(this);
        notifRow.setOrientation(LinearLayout.HORIZONTAL);
        notifRow.setGravity(Gravity.CENTER_VERTICAL);
        notifRow.setPadding(0, dp(10), 0, dp(10));
        notifRow.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, Color.TRANSPARENT, 10), pal.ripple));
        ImageView nIco = new ImageView(this);
        nIco.setImageDrawable(TalqaTheme.icon(this, "eye_off", 20, pal.textSoft));
        nIco.setScaleType(ImageView.ScaleType.CENTER);
        LinearLayout.LayoutParams nilp = new LinearLayout.LayoutParams(dp(26), dp(26));
        nilp.setMarginEnd(dp(12));
        notifRow.addView(nIco, nilp);

        TextView nTitle = new TextView(this);
        nTitle.setText(t("Hide Shade Notification", "\u0625\u062e\u0641\u0627\u0621 \u0625\u0634\u0639\u0627\u0631 \u0627\u0644\u0633\u062a\u0627\u0631\u0629 \u0646\u0647\u0627\u0626\u064a\u0627\u064b"));
        nTitle.setTextColor(pal.textStrong);
        nTitle.setTextSize(13.5f);
        nTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        notifRow.addView(nTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView nChev = new ImageView(this);
        nChev.setImageDrawable(TalqaTheme.icon(this, "chevron_right", 15, pal.muted));
        notifRow.addView(nChev, new LinearLayout.LayoutParams(dp(15), dp(15)));

        notifRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (Build.VERSION.SDK_INT >= 26) {
                        Intent ci = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS);
                        ci.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                        ci.putExtra(Settings.EXTRA_CHANNEL_ID, TalqaServerService.CH_ID);
                        startActivity(ci);
                        return;
                    }
                } catch (Exception ignored) {}
                try {
                    Intent ai = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    ai.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    startActivity(ai);
                } catch (Exception ignored) {}
            }
        });
        infoCard.addView(notifRow);

        root.addView(infoCard, icp);

        // Primary Direct Entry CTA: Open TalqaPhone Hub (Phone & PC sections)
        openAppBtn = new TextView(this);
        openAppBtn.setText(t("Open TalqaPhone \u00b7 Phone & PC", "\u0641\u062a\u062d \u0627\u0644\u062a\u0637\u0628\u064a\u0642 \u00b7 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644 \u0648\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
        openAppBtn.setTextColor(Color.WHITE);
        openAppBtn.setTextSize(14.5f);
        openAppBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        openAppBtn.setGravity(Gravity.CENTER);
        openAppBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "display", 17, Color.WHITE), null, null, null);
        openAppBtn.setCompoundDrawablePadding(dp(8));
        openAppBtn.setPadding(dp(18), dp(14), dp(18), dp(14));
        openAppBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 14), pal.rippleOnAccent));
        openAppBtn.setVisibility(asSettings ? View.GONE : View.VISIBLE);
        openAppBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { openHubAndFinish(); }
        });
        LinearLayout.LayoutParams oap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oap.bottomMargin = dp(12);
        root.addView(openAppBtn, oap);

        // Primary CTA: Scan QR Code (Calm crimson style)
        scanBtn = new TextView(this);
        scanBtn.setText(t("Scan QR Code on PC", "امسح رمز QR من الكمبيوتر"));
        scanBtn.setTextColor(pal.accentText);
        scanBtn.setTextSize(14.5f);
        scanBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        scanBtn.setGravity(Gravity.CENTER);
        scanBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "qr", 17, pal.accentText), null, null, null);
        scanBtn.setCompoundDrawablePadding(dp(8));
        scanBtn.setPadding(dp(18), dp(14), dp(18), dp(14));
        scanBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 14), pal.ripple));
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { openQrScanner(); }
        });
        root.addView(scanBtn);

        remotePcCard = null;

        reconnectBtn = new TextView(this);
        reconnectBtn.setText(t("Reconnect Now", "إعادة الاتصال الآن"));
        reconnectBtn.setTextColor(pal.accentText);
        reconnectBtn.setTextSize(14f);
        reconnectBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        reconnectBtn.setGravity(Gravity.CENTER);
        reconnectBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "refresh", 16, pal.accentText), null, null, null);
        reconnectBtn.setCompoundDrawablePadding(dp(8));
        reconnectBtn.setPadding(dp(18), dp(13), dp(18), dp(13));
        reconnectBtn.setBackground(TalqaTheme.ripple(TalqaTheme.calmActivePill(this, pal, 14), pal.ripple));
        reconnectBtn.setVisibility(View.GONE);
        reconnectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startWifiService();
                TalqaServerService.triggerFastReconnect();
                Toast.makeText(MainActivity.this, t("Reconnecting to PC...", "جاري إعادة الاتصال بالكمبيوتر..."), Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(reconnectBtn);

        disconnectBtn = new TextView(this);
        disconnectBtn.setText(t("Disconnect from PC", "قطع الاتصال بالكمبيوتر"));
        disconnectBtn.setTextColor(pal.danger);
        disconnectBtn.setTextSize(14f);
        disconnectBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        disconnectBtn.setGravity(Gravity.CENTER);
        disconnectBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "close", 16, pal.danger), null, null, null);
        disconnectBtn.setCompoundDrawablePadding(dp(8));
        disconnectBtn.setPadding(dp(18), dp(13), dp(18), dp(13));
        disconnectBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 14), pal.ripple));
        disconnectBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams dcp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dcp.topMargin = dp(10);
        disconnectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { disconnectFromPc(); }
        });
        root.addView(disconnectBtn, dcp);

        keepAliveCard = null;
        powerMgrBtn = null;
        freezeListBtn = null;
        overlayProtectBtn = null;
        keepScreenBtn = null;

        hintTxt = new TextView(this);
        hintTxt.setText(t("Open TalqaPhone on PC → click Connect QR → point your camera to pair instantly.", "افتح TalqaPhone على الكمبيوتر ← اختر ربط QR ← وجّه الكاميرا للربط فوراً."));
        hintTxt.setTextColor(pal.muted);
        hintTxt.setTextSize(12f);
        hintTxt.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(16);
        root.addView(hintTxt, hp);

        TextView verTxt = new TextView(this);
        String verStr = "2.8.8";
        try { verStr = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        verTxt.setText("TalqaPhone v" + verStr);
        verTxt.setTextColor(pal.muted);
        verTxt.setTextSize(11f);
        verTxt.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.topMargin = dp(24);
        root.addView(verTxt, vp);

        scroll.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
    }

    private Drawable withRipple(Drawable content, String rippleHex) {
        return TalqaTheme.ripple(content, Color.parseColor(rippleHex));
    }

    private TextView makePermRow() {
        TextView tv = new TextView(this);
        tv.setTextSize(12.5f);
        tv.setPadding(0, dp(3), 0, dp(3));
        return tv;
    }

    private void updatePermRow(TextView tv, boolean ok, String label) {
        tv.setText((ok ? "✓  " : "○  ") + label);
        tv.setTextColor(ok ? pal.textStrong : pal.muted);
    }

    private void updateOverlayProtectUi() {
        if (overlayProtectBtn == null) return;
        boolean granted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
        if (granted) {
            overlayProtectBtn.setText(t("✓ Anti-Freeze Protection: ACTIVE", "✓ حماية عدم التجميد في الخلفية: مفعلة"));
            overlayProtectBtn.setTextColor(Color.parseColor("#F4F4F5"));
            overlayProtectBtn.setBackground(withRipple(makeCard("#1F2330", 12), "#33FFFFFF"));
            if (isPaired()) {
                try {
                    Intent s = new Intent(this, TalqaServerService.class);
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(s);
                    else startService(s);
                } catch (Exception ignored) {}
            }
        } else {
            overlayProtectBtn.setText(t("Enable Anti-Freeze (Display Over Apps)", "تفعيل منع التجميد (الظهور فوق التطبيقات)"));
            overlayProtectBtn.setTextColor(Color.parseColor("#F59E0B"));
            overlayProtectBtn.setBackground(withRipple(makeCard("#2A2210", 12), "#33FFFFFF"));
        }
    }

    private void openOverlayPermissionSettings() {
        launchingChild = true;
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            }
        } catch (Exception ignored) {}
        try {
            Intent d = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(d);
        } catch (Exception ignored) {}
    }

    private void applyKeepScreenOn(boolean on) {
        try {
            if (on) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Exception ignored) {}
        if (keepScreenBtn != null) {
            keepScreenBtn.setText(on
                    ? t("Keep Screen Awake While Open: ON", "إبقاء الشاشة شغالة أثناء النقل: مفعل")
                    : t("Keep Screen Awake While Open: OFF", "إبقاء الشاشة شغالة أثناء النقل: متوقف"));
            keepScreenBtn.setTextColor(Color.parseColor(on ? "#F4F4F5" : "#9BA1AE"));
            keepScreenBtn.setBackground(withRipple(makeCard(on ? "#232736" : "#1C1E26", 12), "#33FFFFFF"));
        }
    }

    private void toggleKeepScreenOn() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        boolean next = !prefs.getBoolean("keep_screen_on", false);
        prefs.edit().putBoolean("keep_screen_on", next).apply();
        applyKeepScreenOn(next);
    }

    private void openXosPowerManager() {
        launchingChild = true;
        String[][] candidates = new String[][]{
            {"com.transsion.phonemaster", "com.cyin.himgr.powermanager.views.activity.PowerManagerActivity"},
            {"com.transsion.batterylab", "com.android.settings.batterysave.BatteryLab$TranBatteryUsageDetailActivity"}
        };
        for (String[] c : candidates) {
            try {
                Intent i = new Intent();
                i.setComponent(new android.content.ComponentName(c[0], c[1]));
                startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL");
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
            return;
        } catch (Exception ignored) {}
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private void openXosFreezeList() {
        launchingChild = true;
        try {
            Intent i = new Intent();
            i.setComponent(new android.content.ComponentName("com.transsion.phonemaster", "com.cyin.himgr.superclear.view.AccessWithListActivity"));
            startActivity(i);
            return;
        } catch (Exception ignored) {}
        try {
            startActivity(new Intent("com.transsion.settings.action.LIQUID"));
            return;
        } catch (Exception ignored) {}
        openOemBackgroundSettings();
    }

    private void openOemBackgroundSettings() {
        launchingChild = true;
        pendingOemBgReturn = true;
        Toast.makeText(this, t("Enable TalqaPhone Auto-Start / Unrestricted so it never freezes", "فعّل التشغيل التلقائي / بلا قيود لعدم توقف الاتصال"), Toast.LENGTH_LONG).show();
        String[][] candidates = new String[][]{
            {"com.transsion.phonemaster", "com.cyin.himgr.powermanager.views.activity.PowerManagerActivity"},
            {"com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"},
            {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
            {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
            {"com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"},
            {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
            {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"}
        };
        for (String[] c : candidates) {
            try {
                Intent i = new Intent();
                i.setComponent(new android.content.ComponentName(c[0], c[1]));
                startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private void requestNextMissingPermission() {
        if (!hasStoragePerm()) {
            requestAllFilesAccess();
        } else if (!hasBatteryPerm()) {
            requestIgnoreBatteryOptIfNeeded();
        } else if (!hasNotifPerm()) {
            if (Build.VERSION.SDK_INT >= 33) {
                launchingChild = true;
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        } else if (!hasCameraPerm()) {
            launchingChild = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM);
        } else if (!hasOemBgPerm()) {
            openOemBackgroundSettings();
        }
    }

    private void refreshState() {
        boolean pStorage = hasStoragePerm();
        boolean pBattery = hasBatteryPerm();
        boolean pNotif = hasNotifPerm();
        boolean pCam = hasCameraPerm();
        boolean pOemBg = hasOemBgPerm();
        boolean allPerms = pStorage && pBattery && pNotif && pCam && pOemBg;

        permCard.setVisibility(allPerms ? View.GONE : View.VISIBLE);
        if (!allPerms) {
            updatePermRow(permRowStorage, pStorage, t("All Files Access", "صلاحية الوصول لكل الملفات"));
            updatePermRow(permRowBattery, pBattery, t("Unrestricted Battery", "تشغيل بدون قيود البطارية"));
            if (Build.VERSION.SDK_INT >= 33 && permRowNotif != null) {
                updatePermRow(permRowNotif, pNotif, t("Notifications (Connection Status)", "الإشعارات (حالة الاتصال)"));
            }
            updatePermRow(permRowCam, pCam, t("Camera (QR Scanner)", "الكاميرا (لمسح QR)"));
            updatePermRow(permRowOemBg, pOemBg, t("Background Auto-Start (Don't Freeze)", "التشغيل التلقائي في الخلفية"));
            if (!pStorage) permBtn.setText(t("1. Grant Storage Access", "١. منح صلاحية الملفات"));
            else if (!pBattery) permBtn.setText(t("2. Allow Unrestricted Battery", "٢. إلغاء قيود البطارية"));
            else if (!pNotif) permBtn.setText(t("3. Allow Notifications", "٣. السماح بالإشعارات"));
            else if (!pCam) permBtn.setText(t("Allow Camera Access", "السماح بالكاميرا"));
            else permBtn.setText(t("Allow Background Auto-Start", "تفعيل التشغيل التلقائي"));
        }

        infoPhone.setText(t("Phone:  Checking Wi-Fi...", "الهاتف:  جاري فحص الواي فاي..."));
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String myIp = getLocalWifiIp();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        infoPhone.setText(t("Phone:  ", "الهاتف:  ") + (myIp != null ? myIp + ":" + HttpFileServer.PORT : t("Connect to Wi-Fi", "اتصل بالواي فاي")));
                    }
                });
            }
        }).start();

        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String pcHost = prefs.getString("pc_host", "");
        final int pcPort = prefs.getInt("pc_port", 8780);
        String pcName = prefs.getString("pc_name", "");
        boolean paired = isPaired();
        applyRecentsExclusion(false);
        if (openAppBtn != null) {
            openAppBtn.setVisibility(openedAsSettings ? View.GONE : View.VISIBLE);
            if (paired) {
                openAppBtn.setText(t("Open TalqaPhone \u00b7 Phone & PC", "\u0641\u062a\u062d \u0627\u0644\u062a\u0637\u0628\u064a\u0642 \u00b7 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644 \u0648\u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
                openAppBtn.setTextColor(Color.WHITE);
                openAppBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "display", 17, Color.WHITE), null, null, null);
                openAppBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 14), pal.rippleOnAccent));
            } else {
                openAppBtn.setText(t("Continue Without PC", "\u0627\u0644\u062f\u062e\u0648\u0644 \u0628\u062f\u0648\u0646 \u0631\u0628\u0637 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"));
                openAppBtn.setTextColor(pal.textStrong);
                openAppBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "phone", 17, pal.textStrong), null, null, null);
                openAppBtn.setBackground(TalqaTheme.ripple(TalqaTheme.surfacePill(this, pal, 14), pal.ripple));
            }
        }
        applyKeepScreenOn(prefs.getBoolean("keep_screen_on", false));
        updateOverlayProtectUi();

        if (!allPerms) {
            infoPc.setText(t("Grant required permissions above first", "يرجى تفعيل الأذونات المطلوبة أعلاه أولاً"));
            statusTxt.setText(t("Setup", "إعداد"));
            if (liveWifiView != null) liveWifiView.setState(false, true, 3);
            scanBtn.setVisibility(View.VISIBLE);
            scanBtn.setText(t("Complete Permissions First", "أكمل الأذونات أولاً"));
            scanBtn.setAlpha(0.38f);
            scanBtn.setTextColor(pal.muted);
            scanBtn.setBackground(TalqaTheme.card(this, pal.card, 16));
            if (remotePcCard != null) remotePcCard.setVisibility(View.GONE);
            reconnectBtn.setVisibility(View.GONE);
            disconnectBtn.setVisibility(View.GONE);
            if (keepAliveCard != null) keepAliveCard.setVisibility(View.GONE);
            hintTxt.setVisibility(View.VISIBLE);
            hintTxt.setText(t("Finish all permissions above to unlock Scan QR Code.", "أكمل كل الأذونات أعلاه لتفعيل مسح رمز QR."));
        } else if (paired) {
            infoPc.setText(pcName.isEmpty() ? (t("Paired PC:  ", "الكمبيوتر:  ") + pcHost) : (t("PC:  ", "الكمبيوتر:  ") + pcName + "  (" + pcHost + ")"));
            if (pcName.isEmpty()) fetchPcNameAsync(pcHost, pcPort);
            applyLiveStatusUi(TalqaServerService.getLiveLinkState());
            scanBtn.setVisibility(View.GONE);
            if (remotePcCard != null) remotePcCard.setVisibility(View.VISIBLE);
            reconnectBtn.setVisibility(View.VISIBLE);
            disconnectBtn.setVisibility(View.VISIBLE);
            if (keepAliveCard != null) keepAliveCard.setVisibility(View.GONE);
            hintTxt.setVisibility(View.GONE);
        } else {
            infoPc.setText(t("Not paired yet — scan QR code on PC", "غير مقترن — امسح رمز QR على الكمبيوتر"));
            statusTxt.setText(t("Ready", "جاهز"));
            if (liveWifiView != null) liveWifiView.setState(false, true, 3);
            scanBtn.setVisibility(View.VISIBLE);
            scanBtn.setAlpha(1.0f);
            scanBtn.setText(t("Scan QR Code on PC", "امسح رمز QR من الكمبيوتر"));
            scanBtn.setTextColor(Color.WHITE);
            scanBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(TalqaTheme.icon(this, "qr", 17, Color.WHITE), null, null, null);
            scanBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 14), pal.rippleOnAccent));
            if (remotePcCard != null) remotePcCard.setVisibility(View.GONE);
            reconnectBtn.setVisibility(View.GONE);
            disconnectBtn.setVisibility(View.GONE);
            if (keepAliveCard != null) keepAliveCard.setVisibility(View.GONE);
            hintTxt.setVisibility(View.VISIBLE);
            hintTxt.setText(t("Open TalqaPhone on PC → Step 2 (Connect QR) → scan to pair.", "افتح TalqaPhone على الكمبيوتر ← ربط QR ← امسح الرمز."));
        }
    }

    private void disconnectFromPc() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String pcHost = prefs.getString("pc_host", "");
        final int pcPort = prefs.getInt("pc_port", 8780);
        final String token = prefs.getString("token", "");
        prefs.edit()
                .putBoolean("paired_ok", false)
                .remove("pc_host")
                .remove("pc_name")
                .remove("token")
                .remove("remote_url")
                .remove("remote_edge_ip")
                .remove("pc_mac")
                .commit();
        applyRecentsExclusion(false);
        TalqaServerService.cancelAllKeepAlive(this);
        try { stopService(new Intent(this, TalqaServerService.class)); } catch (Exception ignored) {}
        if (!pcHost.isEmpty()) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        URL url = new URL("http://" + pcHost + ":" + pcPort + "/api/companion-unpair");
                        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                        conn.setRequestMethod("POST");
                        conn.setRequestProperty("X-Talqa-Token", token);
                        conn.setConnectTimeout(2000);
                        conn.setReadTimeout(2000);
                        conn.getResponseCode();
                        conn.disconnect();
                    } catch (Exception ignored) {}
                }
            }).start();
        }
        refreshState();
        Toast.makeText(this, t("Disconnected from PC", "تم قطع الاتصال"), Toast.LENGTH_SHORT).show();
    }

    private void startWifiService() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        Intent i = new Intent(this, TalqaServerService.class);
        i.putExtra("pc_host", prefs.getString("pc_host", ""));
        i.putExtra("pc_port", prefs.getInt("pc_port", 8780));
        i.putExtra("token", prefs.getString("token", ""));
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        } catch (Exception ignored) {}
    }

    private void requestIgnoreBatteryOptIfNeeded() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                launchingChild = true;
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            }
        } catch (Exception ignored) {}
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            launchingChild = true;
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            launchingChild = true;
            requestPermissions(new String[]{
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE_LEGACY);
        }
    }

    private void openQrScanner() {
        if (!hasAllRequiredPermissions()) {
            Toast.makeText(this, t("Please grant all required permissions first", "يرجى تفعيل كل الأذونات أولاً"), Toast.LENGTH_SHORT).show();
            return;
        }
        launchingChild = true;
        startActivityForResult(new Intent(this, QrScanActivity.class), REQ_QR);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        launchingChild = false;
        refreshState();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_QR && resultCode == RESULT_OK && data != null) {
            String qr = data.getStringExtra("qr");
            if (qr != null && qr.startsWith("talqa://")) {
                pairWithQr(qr);
            }
        }
    }

    private void pairWithQr(final String qr) {
        try {
            Uri u = Uri.parse(qr);
            final String pcHost = u.getHost();
            final int pcPort = u.getPort() > 0 ? u.getPort() : 8780;
            String seg = u.getPath();
            final String token = (seg != null && seg.startsWith("/")) ? seg.substring(1) : "";
            final String qrPcName = u.getQueryParameter("pc") != null ? u.getQueryParameter("pc") : "";
            final String qrRemoteHost = u.getQueryParameter("r") != null ? u.getQueryParameter("r").trim() : "";
            final String qrRemoteUrl = !qrRemoteHost.isEmpty() ? ("https://" + qrRemoteHost) : "";
            if ((pcHost == null || pcHost.isEmpty()) && qrRemoteUrl.isEmpty() || token.isEmpty()) {
                Toast.makeText(this, t("Invalid QR code", "رمز QR غير صالح"), Toast.LENGTH_SHORT).show();
                return;
            }

            new Thread(new Runnable() {
                @Override
                public void run() {
                    final String myIp = getLocalWifiIp();
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    SharedPreferences.Editor ed = prefs.edit()
                            .putString("pc_host", pcHost != null ? pcHost : "")
                            .putInt("pc_port", pcPort)
                            .putString("pc_name", qrPcName)
                            .putString("token", token);
                    if (!qrRemoteUrl.isEmpty()) ed.putString("remote_url", qrRemoteUrl);
                    ed.apply();

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() { startWifiService(); }
                    });

                    boolean ok = false;
                    // 1. Try direct LAN pairing first when on Wi-Fi
                    if (myIp != null && pcHost != null && !pcHost.isEmpty()) {
                        HttpURLConnection conn = null;
                        try {
                            Thread.sleep(250);
                            URL url = new URL("http://" + pcHost + ":" + pcPort + "/api/companion-pair");
                            conn = (HttpURLConnection) url.openConnection();
                            conn.setRequestMethod("POST");
                            conn.setDoOutput(true);
                            conn.setConnectTimeout(3500);
                            conn.setReadTimeout(3500);
                            conn.setRequestProperty("Content-Type", "application/json");
                            JSONObject body = new JSONObject();
                            body.put("phoneIp", myIp);
                            body.put("phonePort", HttpFileServer.PORT);
                            body.put("phoneName", Build.MODEL);
                            body.put("token", token);
                            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                            OutputStream os = conn.getOutputStream();
                            os.write(bytes);
                            os.flush();
                            os.close();
                            ok = (conn.getResponseCode() == 200);
                        } catch (Exception ignored) {
                        } finally {
                            if (conn != null) conn.disconnect();
                        }
                    }

                    // 2. Fallback: Pair over Remote Cloud (works over 4G/5G or any different Wi-Fi!)
                    if (!ok) {
                        String rUrl = qrRemoteUrl;
                        String rEdgeIp = "";
                        if (rUrl.isEmpty()) {
                            RemoteRendezvous.Endpoint ep = RemoteRendezvous.discoverLatestEndpoint(token, false);
                            if (ep != null) {
                                rUrl = ep.url;
                                rEdgeIp = ep.edgeIp;
                                prefs.edit().putString("remote_url", rUrl).putString("remote_edge_ip", rEdgeIp).apply();
                            }
                        }
                        if (!rUrl.isEmpty()) {
                            try {
                                JSONObject body = new JSONObject();
                                body.put("phoneIp", myIp != null ? myIp : "remote");
                                body.put("phonePort", HttpFileServer.PORT);
                                body.put("phoneName", Build.MODEL);
                                body.put("token", token);
                                body.put("remote", true);
                                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                                int code = RemoteRendezvous.postWithDnsFallback(
                                        rUrl + "/api/companion-pair", rEdgeIp, token, "application/json", bytes, 7000);
                                ok = (code == 200);
                            } catch (Exception ignored) {}
                        }
                    }

                    final boolean finalOk = ok;
                    if (finalOk) {
                        getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putBoolean("paired_ok", true).commit();
                        TalqaServerService.triggerFastReconnect();
                    } else {
                        getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                                .putBoolean("paired_ok", false)
                                .remove("pc_host").remove("remote_url").remove("token").apply();
                        try { stopService(new Intent(MainActivity.this, TalqaServerService.class)); } catch (Exception ignored) {}
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) return;
                            applyRecentsExclusion(false);
                            refreshState();
                            Toast.makeText(MainActivity.this,
                                    finalOk ? t("Connected to PC!", "تم الاتصال بالكمبيوتر!") : t("Failed to reach PC — check Internet", "تعذر الوصول للكمبيوتر — تأكد من الإنترنت"),
                                    Toast.LENGTH_LONG).show();
                            if (finalOk) {
                                openHubAndFinish();
                            }
                        }
                    });
                }
            }).start();
        } catch (Exception e) {
            Toast.makeText(this, t("Invalid QR code", "رمز QR غير صالح"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showInAppUpdateCard(String ver, String url) {
        if (!isTrustedPcApkUrl(url)) return;
        pendingUpdateVer = ver != null ? ver : "";
        pendingUpdateUrl = url;
        updVersionBadge.setText(pendingUpdateVer.isEmpty() ? t("New", "جديد") : ("v" + pendingUpdateVer));
        updDesc.setText(t("A newer version of TalqaPhone is ready to download and install.", "يتوفر إصدار أحدث من TalqaPhone جاهز للتنزيل والتثبيت."));
        updInstallBtn.setText(t("Download & Install", "تنزيل وتثبيت"));
        updInstallBtn.setAlpha(1.0f);
        View pw = updateCard.findViewWithTag("updProgWrap");
        if (pw != null) pw.setVisibility(View.GONE);
        updateCard.setVisibility(View.VISIBLE);
    }

    private void checkPcUpdateInForeground() {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String pcHost = prefs.getString("pc_host", "");
        final int pcPort = prefs.getInt("pc_port", 8780);
        if (pcHost.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    int myVerCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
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
                        final String pcAppVer = obj.optString("appVersion", "");
                        final String apkUrl = "http://" + pcHost + ":" + pcPort + "/download/TalqaPhone.apk";
                        if (pcApkVer > myVerCode) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!isFinishing() && !isDestroyed()) showInAppUpdateCard(pcAppVer, apkUrl);
                                }
                            });
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private void startInAppApkDownload() {
        if (updateDownloading || !isTrustedPcApkUrl(pendingUpdateUrl)) return;
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            launchingChild = true;
            pendingInstallPermRetry = true;
            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                    .putBoolean("pending_install_retry", true)
                    .putString("pending_update_url", pendingUpdateUrl)
                    .putString("pending_update_ver", pendingUpdateVer)
                    .apply();
            Toast.makeText(this, t("Allow TalqaPhone to install updates once", "اسمح لـ TalqaPhone بتثبيت التحديثات مرة واحدة"), Toast.LENGTH_LONG).show();
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {}
            return;
        }
        updateDownloading = true;
        updInstallBtn.setText(t("Downloading...", "جاري التنزيل..."));
        updInstallBtn.setAlpha(0.55f);
        updDesc.setText(t("Downloading TalqaPhone ", "جاري تنزيل TalqaPhone ") + (pendingUpdateVer.isEmpty() ? t("update", "التحديث") : ("v" + pendingUpdateVer)) + "...");
        final View pw = updateCard.findViewWithTag("updProgWrap");
        if (pw != null) pw.setVisibility(View.VISIBLE);

        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                HttpURLConnection conn = null;
                InputStream is = null;
                FileOutputStream fos = null;
                File outFile = new File(getCacheDir(), "TalqaPhone_update.apk");
                try {
                    URL url = new URL(pendingUpdateUrl);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(20000);
                    if (conn.getResponseCode() == 200) {
                        final long total = conn.getContentLengthLong();
                        is = conn.getInputStream();
                        fos = new FileOutputStream(outFile);
                        byte[] buf = new byte[65536];
                        long done = 0;
                        long lastUiTs = 0;
                        int rd;
                        while ((rd = is.read(buf)) > 0) {
                            fos.write(buf, 0, rd);
                            done += rd;
                            long now = System.currentTimeMillis();
                            if (now - lastUiTs >= 100 || (total > 0 && done >= total)) {
                                lastUiTs = now;
                                final int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : 50;
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (isFinishing() || isDestroyed()) return;
                                        updInstallBtn.setText(t("Downloading ", "جاري التنزيل ") + pct + "%");
                                        if (pw != null && pw.getWidth() > 0) {
                                            ViewGroup.LayoutParams lp = updProgFill.getLayoutParams();
                                            lp.width = Math.max(dp(6), (pw.getWidth() * pct) / 100);
                                            updProgFill.setLayoutParams(lp);
                                        }
                                    }
                                });
                            }
                        }
                        fos.flush();
                        ok = outFile.exists() && outFile.length() > 10000 && (total <= 0 || done == total);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (fos != null) try { fos.close(); } catch (Exception ignored) {}
                    if (is != null) try { is.close(); } catch (Exception ignored) {}
                    if (conn != null) conn.disconnect();
                }

                final boolean finalOk = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        updateDownloading = false;
                        if (isFinishing() || isDestroyed()) return;
                        if (finalOk) {
                            updInstallBtn.setText(t("Installing...", "جاري التثبيت..."));
                            updDesc.setText(t("Ready! Confirm Update in the installer.", "جاهز! أكد التحديث في شاشة التثبيت."));
                            launchingChild = true;
                            try {
                                Uri apkUri = Uri.parse("content://" + ApkFileProvider.AUTHORITY + "/update.apk");
                                Intent inst = new Intent(Intent.ACTION_VIEW);
                                inst.setDataAndType(apkUri, "application/vnd.android.package-archive");
                                inst.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(inst);
                            } catch (Exception e) {
                                launchingChild = false;
                                Toast.makeText(MainActivity.this, "Installer failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                            }
                        } else {
                            updInstallBtn.setText(t("Retry Download", "إعادة المحاولة"));
                            updInstallBtn.setAlpha(1.0f);
                            updDesc.setText(t("Download failed — make sure PC & phone are on the same Wi-Fi.", "فشل التنزيل — تأكد أن الهاتف والكمبيوتر على نفس الواي فاي."));
                        }
                    }
                });
            }
        }).start();
    }

    private void fetchPcMacAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String pcHost = prefs.getString("pc_host", "");
                    int pcPort = prefs.getInt("pc_port", 8780);
                    String token = prefs.getString("token", "");
                    if (pcHost.isEmpty() || token.isEmpty()) return;
                    URL url = new URL("http://" + pcHost + ":" + pcPort + "/api/pc-remote/info");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(2500);
                    conn.setReadTimeout(2500);
                    conn.setRequestProperty("X-Talqa-Token", token);
                    if (conn.getResponseCode() == 200) {
                        InputStream is = conn.getInputStream();
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        try {
                            byte[] buf = new byte[2048];
                            int rd;
                            while ((rd = is.read(buf)) > 0) baos.write(buf, 0, rd);
                        } finally {
                            try { is.close(); } catch (Exception ignored) {}
                        }
                        JSONObject obj = new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
                        String mac = obj.optString("mac", "");
                        if (!mac.isEmpty()) {
                            prefs.edit().putString("pc_mac", mac).apply();
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private void fetchPcNameAsync(final String pcHost, final int pcPort) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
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
                        final String name = obj.optString("pcName", "");
                        if (!name.isEmpty()) {
                            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit().putString("pc_name", name).apply();
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!isFinishing() && !isDestroyed()) {
                                        infoPc.setText(t("PC:  ", "الكمبيوتر:  ") + name + "  (" + pcHost + ")");
                                    }
                                }
                            });
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private String getLocalWifiIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces != null) for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                if (!name.startsWith("wlan") && !name.startsWith("ap") && !name.startsWith("rndis") && !name.startsWith("eth")) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                int ip = wi != null ? wi.getIpAddress() : 0;
                if (ip != 0) {
                    return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "." + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private GradientDrawable makeCard(String hex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
