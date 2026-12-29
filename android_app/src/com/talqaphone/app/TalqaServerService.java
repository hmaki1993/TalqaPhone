package com.talqaphone.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TalqaServerService extends Service {
    private static final String TAG = "TalqaService";
    private static final String CH_ID = "talqa_wifi_srv_v2";
    private static final String CH_UPD = "talqa_app_updates";

    public static volatile boolean isRunning = false;
    private static volatile TalqaServerService currentInstance = null;
    private static volatile StatusListener statusListener = null;
    public static volatile String lastReceivedPcClip = "";
    public static volatile String lastSentClipToPc = "";
    public static volatile long suppressClipReadUntil = 0L;

    public interface StatusListener {
        void onLinkState(int state, String pcHost);
    }

    private volatile boolean alive = true;
    private HttpFileServer httpServer;
    private TalqaLinkManager linkManager;
    private ClipboardManager clipMgr;
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;
    private final List<FileObserver> shotObservers = new ArrayList<FileObserver>();
    private ContentObserver mediaShotObserver;
    private final ExecutorService shotExec = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private View keepAliveOverlayView = null;
    private AudioTrack keepAliveAudioTrack = null;
    private View activeFocusClipView = null;
    private final Runnable autoClipReadTask = new Runnable() {
        @Override
        public void run() {
            readClipboardSilently(false);
        }
    };

    private volatile String lastSentShot = "";
    private volatile long lastSentTime = 0L;
    private final java.util.Set<String> inFlightShots = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private final java.util.Set<String> sentShotKeys = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    public static boolean isKeepAliveAudioActive() {
        TalqaServerService srv = currentInstance;
        return srv != null && srv.keepAliveAudioTrack != null;
    }

    public static void setStatusListener(StatusListener listener) {
        statusListener = listener;
        TalqaServerService srv = currentInstance;
        if (listener != null && srv != null && srv.linkManager != null) {
            SharedPreferences prefs = srv.getSharedPreferences("talqa_phone", MODE_PRIVATE);
            listener.onLinkState(srv.linkManager.getState(), prefs.getString("pc_host", ""));
        }
    }

    public static int getLiveLinkState() {
        TalqaServerService srv = currentInstance;
        if (srv != null && srv.linkManager != null) return srv.linkManager.getState();
        return TalqaLinkManager.STATE_SEARCHING;
    }

    public static void triggerFastReconnect() {
        TalqaServerService srv = currentInstance;
        if (srv != null && srv.linkManager != null) {
            srv.linkManager.reconnectNow();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        Notification initNotif = buildNotification("Wi-Fi Server Ready");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(8790, initNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(8790, initNotif);
        }

        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        String token = prefs.getString("token", "");
        httpServer = new HttpFileServer(this, token);
        currentInstance = this;
        isRunning = true;
        try {
            httpServer.start();
        } catch (Exception e) {
            Log.e(TAG, "Start server failed, retrying", e);
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!alive) return;
                    try { httpServer.start(); } catch (Exception e2) { mainHandler.postDelayed(this, 1500L); }
                }
            }, 1200L);
        }

        linkManager = new TalqaLinkManager(this, httpServer, new TalqaLinkManager.Callbacks() {
            @Override
            public void onStateChanged(int state, String pcHost) {
                updateNotificationForState(state, pcHost);
                if (state == TalqaLinkManager.STATE_CONNECTED || state == TalqaLinkManager.STATE_SEARCHING) {
                    ensureScreenOffKeepAlive();
                } else {
                    stopScreenOffKeepAlive();
                }
                StatusListener l = statusListener;
                if (l != null) {
                    try { l.onLinkState(state, pcHost); } catch (Exception ignored) {}
                }
            }

            @Override
            public void onUpdateAvailable(String appVer, String apkUrl) {
                showMobileUpdateNotification(appVer, apkUrl);
            }
        });
        linkManager.start();

        startScreenshotWatchers();
        startClipboardWatcher();
        SmartMediaCompressor.ensureAutoWatcher(this);
        if (prefs.getBoolean("paired_ok", false)
                && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty())) {
            ensureScreenOffKeepAlive();
        }
        TalqaKeepAliveJobService.schedulePeriodic(this);
    }

    /**
     * Maintains a zero-CPU, completely silent static AudioTrack loop while paired on LAN.
     * On Infinix/Tecno XOS (Usf_Hiber), float_window only prevents freezing while the screen
     * is ON; once screen turns OFF, Usf_Hiber freezes the UID after 5s and Netd destroys all
     * TCP sockets unless an active audio/media session is present. This uses pure zero PCM
     * samples without requesting audio focus so it never interrupts music, videos, or calls.
     */
    private synchronized void ensureScreenOffKeepAlive() {
        if (!alive || keepAliveAudioTrack != null) return;
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (!prefs.getBoolean("paired_ok", false)
                || (prefs.getString("pc_host", "").isEmpty() && prefs.getString("remote_url", "").isEmpty())) return;
        try {
            int sampleRate = 8000;
            int frameCount = sampleRate; // 1 second of silence (16 KB)
            byte[] silence = new byte[frameCount * 2];
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(silence.length)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            track.write(silence, 0, silence.length);
            track.setLoopPoints(0, frameCount, -1);
            track.setVolume(0.0f);
            track.play();
            keepAliveAudioTrack = track;
            Log.i(TAG, "Started silent screen-off anti-freeze AudioTrack");
        } catch (Exception e) {
            Log.w(TAG, "Screen-off anti-freeze AudioTrack skipped: " + e.getMessage());
        }
    }

    private synchronized void stopScreenOffKeepAlive() {
        AudioTrack t = keepAliveAudioTrack;
        keepAliveAudioTrack = null;
        if (t == null) return;
        try { t.pause(); } catch (Exception ignored) {}
        try { t.stop(); } catch (Exception ignored) {}
        try { t.release(); } catch (Exception ignored) {}
    }

    /**
     * Attaches a 1x1 completely transparent, non-touchable overlay when SYSTEM_ALERT_WINDOW
     * is granted. On Infinix/Tecno XOS (Usf_Hiber), an active float_window exempts the
     * background process from being frozen 4.5s after leaving the app.
     */
    private void ensureKeepAliveOverlay() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!alive || keepAliveOverlayView != null) return;
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(TalqaServerService.this)) return;
                try {
                    WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                    if (wm == null) return;
                    View v = new View(TalqaServerService.this);
                    v.setAlpha(0f);
                    int type = (Build.VERSION.SDK_INT >= 26)
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            1, 1, type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.START;
                    lp.x = 0;
                    lp.y = 0;
                    wm.addView(v, lp);
                    keepAliveOverlayView = v;
                    Log.i(TAG, "Attached 1x1 keep-alive overlay (anti-freeze)");
                } catch (Exception e) {
                    Log.w(TAG, "Keep-alive overlay attach skipped: " + e.getMessage());
                }
            }
        });
    }

    private void removeKeepAliveOverlay() {
        final View v = keepAliveOverlayView;
        keepAliveOverlayView = null;
        if (v == null) return;
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.removeViewImmediate(v);
        } catch (Exception ignored) {}
    }

    private void updateNotificationForState(int state, String pcHost) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            String msg;
            if (state == TalqaLinkManager.STATE_CONNECTED) {
                msg = "Connected to " + (pcHost != null && !pcHost.isEmpty() ? pcHost : "PC");
            } else if (state == TalqaLinkManager.STATE_NO_WIFI) {
                msg = "Waiting for Wi-Fi / USB...";
            } else if (state == TalqaLinkManager.STATE_UNPAIRED) {
                msg = "Ready — Scan QR to connect";
            } else {
                msg = "Searching for PC" + (pcHost != null && !pcHost.isEmpty() ? (" (" + pcHost + ")") : "") + "...";
            }
            nm.notify(8790, buildNotification(msg));
        } catch (Exception ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (intent != null && intent.hasExtra("token")) {
            SharedPreferences.Editor ed = prefs.edit();
            String extraHost = intent.getStringExtra("pc_host");
            if (extraHost != null && !extraHost.isEmpty()) ed.putString("pc_host", extraHost);
            if (intent.hasExtra("pc_port")) ed.putInt("pc_port", intent.getIntExtra("pc_port", 8780));
            String extraTok = intent.getStringExtra("token");
            if (extraTok != null) ed.putString("token", extraTok);
            ed.apply();
            if (httpServer != null) httpServer.setToken(prefs.getString("token", ""));
            if (linkManager != null) linkManager.onCredentialsUpdated();
        } else {
            if (httpServer != null) httpServer.setToken(prefs.getString("token", ""));
            if (linkManager != null) linkManager.reconnectNow();
        }
        if (prefs.getBoolean("paired_ok", false)
                && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty())) {
            ensureScreenOffKeepAlive();
            TalqaKeepAliveJobService.schedulePeriodic(this);
        }
        return START_STICKY;
    }

    private void startScreenshotWatchers() {
        String[] dirs = new String[]{
            "/storage/emulated/0/Pictures/Screenshots",
            "/storage/emulated/0/DCIM/Screenshots",
            "/storage/emulated/0/Screenshots",
            "/storage/emulated/0/Pictures/Screenshot",
            "/storage/emulated/0/DCIM/ScreenShot"
        };
        int mask = FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.CREATE;
        for (final String d : dirs) {
            final File f = new File(d);
            if (!f.exists()) continue;
            FileObserver obs = (Build.VERSION.SDK_INT >= 29)
                    ? new FileObserver(f, mask) {
                        @Override
                        public void onEvent(int event, final String fileName) {
                            onScreenshotFileEvent(d, fileName);
                        }
                    }
                    : new FileObserver(d, mask) {
                        @Override
                        public void onEvent(int event, final String fileName) {
                            onScreenshotFileEvent(d, fileName);
                        }
                    };
            obs.startWatching();
            shotObservers.add(obs);
        }

        try {
            mediaShotObserver = new ContentObserver(mainHandler) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    scheduleMediaShotCheck();
                    // Android 11-15 sets IS_PENDING=1 first, then clears it ~500-1000ms later
                    mainHandler.postDelayed(new Runnable() {
                        @Override public void run() { scheduleMediaShotCheck(); }
                    }, 1100L);
                }
            };
            getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaShotObserver);
        } catch (Exception ignored) {}
    }

    private void onScreenshotFileEvent(String dir, String fileName) {
        if (fileName == null || fileName.startsWith(".") || fileName.startsWith(".pending")) return;
        String low = fileName.toLowerCase(Locale.US);
        if (!low.endsWith(".png") && !low.endsWith(".jpg") && !low.endsWith(".jpeg") && !low.endsWith(".webp")) return;
        triggerScreenshotPush(dir + "/" + fileName);
    }

    private void scheduleMediaShotCheck() {
        if (!alive || shotExec.isShutdown()) return;
        try {
            shotExec.execute(new Runnable() {
                @Override public void run() { checkLatestMediaStoreShot(); }
            });
        } catch (Exception ignored) {}
    }

    private void checkLatestMediaStoreShot() {
        Cursor c = null;
        try {
            String[] proj = { MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DATE_MODIFIED };
            String sel = (Build.VERSION.SDK_INT >= 29) ? (MediaStore.Images.Media.IS_PENDING + "=0") : null;
            if (Build.VERSION.SDK_INT >= 30) {
                Bundle qArgs = new Bundle();
                if (sel != null) qArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel);
                qArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.Images.Media.DATE_MODIFIED + " DESC");
                qArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, 5);
                c = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, qArgs, null);
            } else {
                c = getContentResolver().query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        proj, sel, null,
                        MediaStore.Images.Media.DATE_MODIFIED + " DESC LIMIT 5");
            }
            if (c != null) {
                long nowSec = System.currentTimeMillis() / 1000L;
                while (c.moveToNext()) {
                    String path = c.getString(0);
                    long addedSec = c.getLong(1);
                    long modSec = c.getLong(2);
                    long latestSec = Math.max(addedSec, modSec);
                    if (path == null || Math.abs(nowSec - latestSec) > 30) continue;
                    String name = new File(path).getName().toLowerCase(Locale.US);
                    if (name.startsWith(".") || name.startsWith(".pending")) continue;
                    String low = path.toLowerCase(Locale.US);
                    if (low.contains("/screenshots/") || low.contains("/screenshot/")
                            || name.startsWith("screenshot") || name.startsWith("screen_shot") || low.contains("3finger")) {
                        triggerScreenshotPush(path);
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
    }

    private void triggerScreenshotPush(final String fullPath) {
        if (!alive || fullPath == null || shotExec.isShutdown()) return;
        long now = System.currentTimeMillis();
        if (fullPath.equals(lastSentShot) && (now - lastSentTime) < 1200L) return;
        if (!inFlightShots.add(fullPath)) return;
        lastSentShot = fullPath;
        lastSentTime = now;
        try {
            shotExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        pushScreenshotToPc(new File(fullPath));
                    } finally {
                        inFlightShots.remove(fullPath);
                    }
                }
            });
        } catch (Exception e) {
            inFlightShots.remove(fullPath);
        }
    }

    private void pushScreenshotToPc(File file) {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        if (!prefs.getBoolean("paired_ok", false)) return;
        String token = prefs.getString("token", "");
        try {
            long prevLen = -1L;
            for (int w = 0; w < 24; w++) {
                if (file.exists()) {
                    long len = file.length();
                    if (len > 1000 && len == prevLen) break;
                    prevLen = len;
                }
                Thread.sleep(150);
            }
            if (!file.exists() || file.length() <= 1000) return;

            String sentKey = file.getAbsolutePath() + ":" + file.length();
            if (sentShotKeys.contains(sentKey)) return;

            String encName = URLEncoder.encode(file.getName(), "UTF-8");
            String edgeIp = prefs.getString("remote_edge_ip", "");
            java.util.List<String> bases = new java.util.ArrayList<String>();
            String active = TalqaLinkManager.getActivePcBaseUrl(this);
            if (active != null && !active.isEmpty()) bases.add(active);
            String pcHost = prefs.getString("pc_host", "");
            int pcPort = prefs.getInt("pc_port", 8780);
            if (!pcHost.isEmpty()) {
                String lan = "http://" + pcHost + ":" + pcPort;
                if (!bases.contains(lan)) bases.add(lan);
            }
            String rem = prefs.getString("remote_url", "");
            if (!rem.isEmpty()) {
                String cleanRem = rem.endsWith("/") ? rem.substring(0, rem.length() - 1) : rem;
                if (!bases.contains(cleanRem)) bases.add(cleanRem);
            }
            if (bases.isEmpty()) return;

            for (int attempt = 0; attempt < 2; attempt++) {
                for (String baseUrl : bases) {
                    String fullUrl = baseUrl + "/api/phone-screenshot?name=" + encName;
                    int code = -1;
                    try {
                        if (baseUrl.startsWith("https://")) {
                            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream((int) Math.min(file.length(), 8 * 1024 * 1024));
                            FileInputStream fis = new FileInputStream(file);
                            try {
                                byte[] buf = new byte[65536];
                                int rd;
                                while ((rd = fis.read(buf)) > 0) baos.write(buf, 0, rd);
                            } finally {
                                try { fis.close(); } catch (Exception ignored) {}
                            }
                            code = RemoteRendezvous.postWithDnsFallback(fullUrl, edgeIp, token, "application/octet-stream", baos.toByteArray(), 15000);
                        } else {
                            HttpURLConnection conn = null;
                            try {
                                URL url = new URL(fullUrl);
                                conn = (HttpURLConnection) url.openConnection();
                                conn.setRequestMethod("POST");
                                conn.setDoOutput(true);
                                conn.setConnectTimeout(5000);
                                conn.setReadTimeout(12000);
                                conn.setRequestProperty("Content-Type", "application/octet-stream");
                                conn.setRequestProperty("X-Talqa-Token", token);
                                conn.setFixedLengthStreamingMode(file.length());
                                OutputStream os = conn.getOutputStream();
                                FileInputStream fis = new FileInputStream(file);
                                try {
                                    byte[] buf = new byte[65536];
                                    int rd;
                                    while ((rd = fis.read(buf)) > 0) os.write(buf, 0, rd);
                                    os.flush();
                                } finally {
                                    try { fis.close(); } catch (Exception ignored) {}
                                    try { os.close(); } catch (Exception ignored) {}
                                }
                                code = conn.getResponseCode();
                            } finally {
                                if (conn != null) conn.disconnect();
                            }
                        }
                    } catch (Exception ignored) {}
                    if (code >= 200 && code < 300) {
                        synchronized (sentShotKeys) {
                            if (sentShotKeys.size() >= 64) {
                                java.util.Iterator<String> it = sentShotKeys.iterator();
                                if (it.hasNext()) { it.next(); it.remove(); }
                            }
                            sentShotKeys.add(sentKey);
                        }
                        Log.i(TAG, "Instant screenshot pushed " + file.getName() + " -> HTTP " + code);
                        return;
                    }
                }
                if (attempt == 0) Thread.sleep(600);
            }
            Log.w(TAG, "Push screenshot failed on all endpoints: " + file.getName());
        } catch (Exception e) {
            Log.w(TAG, "Push screenshot failed: " + e.getMessage());
        }
    }

    private void showMobileUpdateNotification(String appVer, String apkUrl) {
        try {
            Intent openApp = new Intent(this, MainActivity.class);
            openApp.putExtra("open_update", true);
            openApp.putExtra("update_ver", appVer != null ? appVer : "");
            openApp.putExtra("update_url", apkUrl != null ? apkUrl : "");
            openApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 8791, openApp, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CH_UPD)
                    : new Notification.Builder(this);
            String title = (appVer != null && !appVer.isEmpty())
                    ? ("TalqaPhone Update v" + appVer)
                    : "TalqaPhone Update Available";
            Notification n = b.setContentTitle(title)
                    .setContentText("Tap to open TalqaPhone & install the update")
                    .setSmallIcon(R.drawable.ic_stat_talqa)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_ALL)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(8791, n);
        } catch (Exception ignored) {}
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                try { nm.deleteNotificationChannel("talqa_wifi_srv"); } catch (Exception ignored) {}
                try { nm.deleteNotificationChannel("talqa_wifi_srv_min"); } catch (Exception ignored) {}
                NotificationChannel ch = new NotificationChannel(CH_ID, "TalqaPhone Connection", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);

                NotificationChannel chUpd = new NotificationChannel(CH_UPD, "TalqaPhone Updates", NotificationManager.IMPORTANCE_HIGH);
                chUpd.setDescription("Alerts when a new TalqaPhone mobile update is ready");
                nm.createNotificationChannel(chUpd);
            }
        }
    }

    public static void triggerPushClipWithToast() {
        TalqaServerService srv = currentInstance;
        if (srv != null && srv.alive) {
            srv.readClipboardSilently(true);
        }
    }

    public static void scheduleAutoClipRead(long delayMs) {
        TalqaServerService srv = currentInstance;
        if (srv == null || !srv.alive) return;
        if (SystemClock.elapsedRealtime() < suppressClipReadUntil) return;
        srv.mainHandler.removeCallbacks(srv.autoClipReadTask);
        srv.mainHandler.postDelayed(srv.autoClipReadTask, Math.max(60L, delayMs));
    }

    public static void writeClipboardSilently(final android.content.ClipData clip, final String toastMsg) {
        final TalqaServerService srv = currentInstance;
        if (clip == null) return;
        // Writing to clipboard does NOT require window focus — doing it directly avoids
        // stealing focus from the active app, so the keyboard never hides and screen never flickers!
        suppressClipReadUntil = SystemClock.elapsedRealtime() + 4500L;
        if (srv == null || !srv.alive) return;
        srv.mainHandler.removeCallbacks(srv.autoClipReadTask);
        srv.mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager cm = (ClipboardManager) srv.getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        suppressClipReadUntil = SystemClock.elapsedRealtime() + 4500L;
                        cm.setPrimaryClip(clip);
                        if (Build.VERSION.SDK_INT >= 26) {
                            try {
                                android.content.ClipDescription d = cm.getPrimaryClipDescription();
                                if (d != null) srv.lastReadClipTimestamp = d.getTimestamp();
                            } catch (Exception ignored) {}
                        }
                        Log.i(TAG, "Clipboard updated directly (zero focus theft, zero echo)");
                    }
                } catch (Exception e) {
                    Log.w(TAG, "setPrimaryClip failed: " + e.getMessage());
                }
                if (toastMsg != null && !toastMsg.isEmpty()) {
                    try {
                        android.widget.Toast.makeText(srv.getApplicationContext(), toastMsg, android.widget.Toast.LENGTH_SHORT).show();
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    private volatile long lastAutoReadMs = 0L;
    private volatile long lastReadClipTimestamp = -1L;

    /**
     * Checks ClipDescription metadata WITHOUT triggering Android 12-16's
     * "TalqaPhone pasted from your clipboard" toast!
     * NOTE: Never reject based on hasMimeType() before overlay focus because some
     * Android 10-16 ROMs return empty/incomplete MIME lists without window focus.
     */
    private boolean shouldSkipClipByDescription(ClipboardManager cm, boolean force) {
        if (cm == null) return true;
        try {
            android.content.ClipDescription desc = cm.getPrimaryClipDescription();
            if (desc == null) return false;
            CharSequence lbl = desc.getLabel();
            if (lbl != null) {
                String ls = lbl.toString();
                if ("TalqaPhone".equals(ls) || "TalqaInput".equals(ls)) return true;
            }
            if (!force && Build.VERSION.SDK_INT >= 26) {
                long ts = desc.getTimestamp();
                if (ts > 0 && ts == lastReadClipTimestamp) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    public void readClipboardSilently(final boolean showToast) {
        if (!alive) return;
        long now = SystemClock.elapsedRealtime();
        if (!showToast && (now < suppressClipReadUntil || (now - lastAutoReadMs) < 600L)) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!alive) return;
                long nowRun = SystemClock.elapsedRealtime();
                if (!showToast && nowRun < suppressClipReadUntil) return;
                lastAutoReadMs = nowRun;
                runWithOverlayFocus(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (!showToast && SystemClock.elapsedRealtime() < suppressClipReadUntil) return;
                            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (cm == null || !cm.hasPrimaryClip()) return;
                            if (!showToast && shouldSkipClipByDescription(cm, false)) return;
                            android.content.ClipData cd = cm.getPrimaryClip();
                            if (cd == null || cd.getItemCount() == 0) return;
                            if (Build.VERSION.SDK_INT >= 26) {
                                try {
                                    android.content.ClipDescription d = cd.getDescription();
                                    if (d != null && d.getTimestamp() > 0) lastReadClipTimestamp = d.getTimestamp();
                                } catch (Exception ignored) {}
                            }
                            android.content.ClipData.Item item = cd.getItemAt(0);
                            if (item.getUri() != null) return; // Never coerce image/file URI to text!
                            CharSequence cs = item.getText();
                            if (cs == null) {
                                try { cs = item.coerceToText(TalqaServerService.this); } catch (Exception ignored) {}
                            }
                            if (cs == null) return;
                            String txt = cs.toString();
                            if (txt.isEmpty() || txt.startsWith("content://")) return;
                            if (!showToast && (txt.equals(lastReceivedPcClip) || txt.equals(lastSentClipToPc))) return;
                            Log.i(TAG, "Auto-syncing phone clipboard text to PC (" + txt.length() + " chars)");
                            pushTextToPcAsync(TalqaServerService.this, txt, showToast);
                        } catch (Exception e) {
                            Log.w(TAG, "readClipboardSilently failed: " + e.getMessage());
                        }
                    }
                });
            }
        });
    }

    /**
     * Briefly attaches a 1x1 completely transparent, non-touchable focusable overlay
     * to gain genuine Android window focus for ~25ms, executes the clipboard action inside
     * onWindowFocusChanged(true), then removes it immediately.
     * Prefers TYPE_ACCESSIBILITY_OVERLAY via TalqaClipAccessibilityService (triggers ZERO
     * "displaying over other apps" system notification!), falling back to TYPE_APPLICATION_OVERLAY.
     */
    private void runWithOverlayFocus(final Runnable action) {
        final Context overlayCtx;
        final int type;
        if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) {
            overlayCtx = this;
            type = (Build.VERSION.SDK_INT >= 26)
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
        } else {
            action.run();
            return;
        }
        final WindowManager wm = (WindowManager) overlayCtx.getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            action.run();
            return;
        }
        if (activeFocusClipView != null) {
            try {
                WindowManager prevWm = (WindowManager) activeFocusClipView.getContext().getSystemService(WINDOW_SERVICE);
                if (prevWm != null) prevWm.removeViewImmediate(activeFocusClipView);
            } catch (Exception ignored) {}
            activeFocusClipView = null;
        }
        final boolean[] done = new boolean[]{false};
        final View[] holder = new View[1];
        final Runnable cleanupAndRun = new Runnable() {
            @Override
            public void run() {
                if (done[0]) return;
                done[0] = true;
                try { action.run(); } catch (Exception ignored) {}
                View fv = holder[0];
                if (fv != null) {
                    try { wm.removeViewImmediate(fv); } catch (Exception ignored) {}
                    if (activeFocusClipView == fv) activeFocusClipView = null;
                }
            }
        };
        View focusView = new View(overlayCtx) {
            @Override
            public void onWindowFocusChanged(boolean hasWindowFocus) {
                super.onWindowFocusChanged(hasWindowFocus);
                if (hasWindowFocus && !done[0]) {
                    mainHandler.post(cleanupAndRun);
                }
            }
        };
        focusView.setAlpha(0f);
        holder[0] = focusView;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        try {
            wm.addView(focusView, lp);
            activeFocusClipView = focusView;
            mainHandler.postDelayed(cleanupAndRun, 380L);
        } catch (Exception e) {
            action.run();
        }
    }

    private void startClipboardWatcher() {
        try {
            clipMgr = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipMgr != null) {
                clipListener = new ClipboardManager.OnPrimaryClipChangedListener() {
                    @Override
                    public void onPrimaryClipChanged() {
                        if (SystemClock.elapsedRealtime() < suppressClipReadUntil) return;
                        if (shouldSkipClipByDescription(clipMgr, false)) return;
                        if (Build.VERSION.SDK_INT >= 29) {
                            // Never call getPrimaryClip() in background on Android 10-16 (avoids wasted access toast!)
                            scheduleAutoClipRead(220L);
                            return;
                        }
                        try {
                            android.content.ClipData cd = clipMgr.getPrimaryClip();
                            if (cd == null || cd.getItemCount() == 0) {
                                scheduleAutoClipRead(160L);
                                return;
                            }
                            android.content.ClipData.Item item = cd.getItemAt(0);
                            if (item.getUri() != null) return;
                            CharSequence cs = item.getText();
                            if (cs == null) return;
                            String txt = cs.toString();
                            if (txt.isEmpty() || txt.startsWith("content://") || txt.equals(lastReceivedPcClip) || txt.equals(lastSentClipToPc)) return;
                            pushTextToPcAsync(TalqaServerService.this, txt, false);
                        } catch (Exception ignored) {
                            scheduleAutoClipRead(160L);
                        }
                    }
                };
                clipMgr.addPrimaryClipChangedListener(clipListener);
            }
        } catch (Exception ignored) {}
    }

    public static void pushTextToPcAsync(final Context ctx, final String text, final boolean showToast) {
        if (text == null || text.isEmpty() || text.length() > 65536) return;
        final SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", MODE_PRIVATE);
        final String baseUrl = TalqaLinkManager.getActivePcBaseUrl(ctx);
        final String edgeIp = prefs.getString("remote_edge_ip", "");
        final String token = prefs.getString("token", "");
        if (baseUrl.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    JSONObject body = new JSONObject();
                    body.put("text", text);
                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    int code = RemoteRendezvous.postWithDnsFallback(
                            baseUrl + "/api/phone-clip-text", edgeIp, token, "application/json", bytes, 8000);
                    ok = (code == 200);
                    if (ok) {
                        lastSentClipToPc = text;
                        lastReceivedPcClip = text;
                        Log.i(TAG, "Pushed phone clipboard text to PC -> HTTP 200");
                    } else {
                        Log.w(TAG, "Push phone clipboard text failed -> HTTP " + code);
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Push phone clipboard text error: " + e.getMessage());
                }
                if (showToast) {
                    final boolean finalOk = ok;
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            android.widget.Toast.makeText(ctx.getApplicationContext(),
                                    finalOk ? "Copied to PC!" : "PC not reachable",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private Notification buildNotification(String text) {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);

        Intent clipIntent = new Intent(this, ClipTrampolineActivity.class);
        clipIntent.putExtra("mode", "push_clip");
        clipIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent clipPi = PendingIntent.getActivity(this, 8792, clipIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        Notification n = b.setContentTitle("TalqaPhone")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_talqa)
                .setContentIntent(pi)
                .addAction(0, "Send Clipboard to PC", clipPi)
                .setPriority(Notification.PRIORITY_LOW)
                .setOngoing(true)
                .build();
        n.flags |= Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT;
        return n;
    }

    public static void startServiceCompat(Context ctx) {
        try {
            Context appCtx = ctx.getApplicationContext();
            SharedPreferences prefs = appCtx.getSharedPreferences("talqa_phone", MODE_PRIVATE);
            Intent srv = new Intent(appCtx, TalqaServerService.class);
            srv.setPackage(appCtx.getPackageName());
            srv.putExtra("pc_host", prefs.getString("pc_host", ""));
            srv.putExtra("pc_port", prefs.getInt("pc_port", 8780));
            srv.putExtra("token", prefs.getString("token", ""));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(srv);
            } else {
                appCtx.startService(srv);
            }
        } catch (Exception e) {
            Log.w(TAG, "startServiceCompat failed: " + e.getMessage());
        }
    }

    public static void scheduleImmediateRecovery(Context ctx) {
        try {
            Context appCtx = ctx.getApplicationContext();
            SharedPreferences prefs = appCtx.getSharedPreferences("talqa_phone", MODE_PRIVATE);
            boolean paired = prefs.getBoolean("paired_ok", false)
                    && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty());
            if (!paired) return;

            // 1. Direct restart attempt
            startServiceCompat(appCtx);

            // 2. Explicit broadcast to BootAndUpdateReceiver
            Intent wake = new Intent(appCtx, BootAndUpdateReceiver.class);
            wake.setAction("com.talqaphone.app.ACTION_WAKE");
            try { appCtx.sendBroadcast(wake); } catch (Exception ignored) {}

            // 3. Exact/AllowWhileIdle AlarmManager retries (+1s and +4.5s)
            AlarmManager am = (AlarmManager) appCtx.getSystemService(ALARM_SERVICE);
            if (am != null) {
                int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi1 = PendingIntent.getBroadcast(appCtx, 8799, wake, piFlags);
                PendingIntent pi2 = PendingIntent.getBroadcast(appCtx, 8798, wake, piFlags);
                long now = SystemClock.elapsedRealtime();
                boolean canExact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
                if (canExact && Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 1000L, pi1);
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 4500L, pi2);
                } else if (Build.VERSION.SDK_INT >= 23) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 1000L, pi1);
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 4500L, pi2);
                } else {
                    am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 1000L, pi1);
                    am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + 4500L, pi2);
                }
            }

            // 4. system_server JobScheduler one-shot + periodic watchdog (survives process kill)
            TalqaKeepAliveJobService.scheduleImmediateRecovery(appCtx);
            TalqaKeepAliveJobService.schedulePeriodic(appCtx);
        } catch (Exception e) {
            Log.w(TAG, "scheduleImmediateRecovery failed: " + e.getMessage());
        }
    }

    public static void cancelAllKeepAlive(Context ctx) {
        try {
            Context appCtx = ctx.getApplicationContext();
            AlarmManager am = (AlarmManager) appCtx.getSystemService(ALARM_SERVICE);
            if (am != null) {
                Intent wake = new Intent(appCtx, BootAndUpdateReceiver.class);
                wake.setAction("com.talqaphone.app.ACTION_WAKE");
                int piFlags = PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi1 = PendingIntent.getBroadcast(appCtx, 8799, wake, piFlags);
                if (pi1 != null) am.cancel(pi1);
                PendingIntent pi2 = PendingIntent.getBroadcast(appCtx, 8798, wake, piFlags);
                if (pi2 != null) am.cancel(pi2);
            }
            TalqaKeepAliveJobService.cancelAll(appCtx);
        } catch (Exception ignored) {}
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try {
            if (rootIntent != null && rootIntent.getComponent() != null) {
                String cls = rootIntent.getComponent().getClassName();
                if (cls != null && cls.endsWith("ClipTrampolineActivity")) {
                    super.onTaskRemoved(rootIntent);
                    return;
                }
            }
        } catch (Exception ignored) {}
        Log.i(TAG, "onTaskRemoved — keeping service alive and scheduling recovery");
        scheduleImmediateRecovery(getApplicationContext());
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        alive = false;
        if (currentInstance == this) {
            currentInstance = null;
            isRunning = false;
        }
        mainHandler.removeCallbacksAndMessages(null);
        stopScreenOffKeepAlive();
        removeKeepAliveOverlay();
        try {
            View fv = activeFocusClipView;
            activeFocusClipView = null;
            if (fv != null) {
                WindowManager wm = (WindowManager) fv.getContext().getSystemService(WINDOW_SERVICE);
                if (wm != null) wm.removeViewImmediate(fv);
            }
        } catch (Exception ignored) {}
        if (linkManager != null) linkManager.stop();
        try { if (clipMgr != null && clipListener != null) clipMgr.removePrimaryClipChangedListener(clipListener); } catch (Exception ignored) {}
        for (FileObserver obs : shotObservers) {
            try { obs.stopWatching(); } catch (Exception ignored) {}
        }
        shotObservers.clear();
        try { if (mediaShotObserver != null) getContentResolver().unregisterContentObserver(mediaShotObserver); } catch (Exception ignored) {}
        if (httpServer != null) httpServer.stop();
        try { shotExec.shutdownNow(); } catch (Exception ignored) {}
        try {
            SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            if (prefs.getBoolean("paired_ok", false)
                    && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty())) {
                Log.i(TAG, "onDestroy while still paired — scheduling immediate recovery");
                scheduleImmediateRecovery(getApplicationContext());
            }
        } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
