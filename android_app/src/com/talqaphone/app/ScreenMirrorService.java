package com.talqaphone.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Hardware-accelerated GPU H.264 (MediaCodec + MediaProjection) screen streaming engine.
 * - Streams raw Annex-B H.264 frames at up to 60 FPS / 1080p over Wi-Fi Direct, USB, or 4G/5G Cloud Tunnel
 * - Zero CPU pixel copies (Surface-to-Surface GPU encoding)
 * - Zero-lag backpressure (drops stale queue and forces IDR keyframe on network hiccups)
 * - Keeps MediaProjection + VirtualDisplay warm (setSurface(null) when idle -> 0% CPU/battery, instant resume!)
 * - Automatically detects Portrait <-> Landscape rotation and resizes stream on the fly
 */
public class ScreenMirrorService extends Service {
    private static final String TAG = "TalqaScrMirror";
    public static final String ACTION_INIT_PROJECTION = "com.talqaphone.app.INIT_PROJECTION";
    public static final String ACTION_STOP_PROJECTION = "com.talqaphone.app.STOP_PROJECTION";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    private static final String CH_ID = "talqa_screen_mirror";
    private static final String CH_PERM_ID = "talqa_screen_perm";
    private static final int NOTIF_ID = 8795;
    private static final int PERM_NOTIF_ID = 8797;

    private static final Object STATE_LOCK = new Object();
    private static volatile ScreenMirrorService instance = null;
    private static volatile boolean permissionDenied = false;
    private static volatile boolean permissionPending = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MediaProjection mediaProjection = null;
    private VirtualDisplay virtualDisplay = null;
    private volatile MediaCodec encoder = null;
    private Surface inputSurface = null;
    private volatile Thread drainThread = null;
    private volatile boolean encoding = false;
    private volatile boolean waitingForIdrAfterDrop = false;
    private volatile boolean rotationDirty = false;

    private volatile byte[] lastConfigNal = null;
    private volatile int activeEncW = 0;
    private volatile int activeEncH = 0;
    private volatile int activeRealW = 720;
    private volatile int activeRealH = 1576;
    private volatile int activeDpi = 320;
    private volatile int activeMaxDim = 1280;
    private volatile int activeBitrate = 6000000;
    private volatile int activeFps = 60;

    private static final class Frame {
        final byte flag; // 0=delta, 1=keyframe, 2=sps/pps config, 3=meta json, 4=status json
        final byte[] data;
        Frame(byte flag, byte[] data) {
            this.flag = flag;
            this.data = data;
        }
    }

    private volatile ArrayBlockingQueue<Frame> activeSink = null;

    public static boolean hasActiveProjection() {
        ScreenMirrorService s = instance;
        return s != null && s.mediaProjection != null;
    }

    public static void notifyPermissionResult(boolean granted) {
        synchronized (STATE_LOCK) {
            permissionPending = false;
            permissionDenied = !granted;
            STATE_LOCK.notifyAll();
        }
    }

    public static int[] getDisplayRealSize(Context ctx) {
        int w = 720, h = 1576, dpi = 320;
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Rect b = wm.getMaximumWindowMetrics().getBounds();
                    if (b.width() > 100 && b.height() > 100) {
                        w = b.width();
                        h = b.height();
                    }
                    int d = ctx.getResources().getConfiguration().densityDpi;
                    if (d > 0) dpi = d;
                } else {
                    DisplayMetrics dm = new DisplayMetrics();
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    if (dm.widthPixels > 100 && dm.heightPixels > 100) {
                        w = dm.widthPixels;
                        h = dm.heightPixels;
                        dpi = dm.densityDpi > 0 ? dm.densityDpi : 320;
                    }
                }
            }
        } catch (Exception ignored) {}
        return new int[]{w, h, dpi};
    }

    private static int align16(int v) {
        int a = (v / 16) * 16;
        return Math.max(256, a);
    }

    private static int[] calcEncodedSize(int realW, int realH, int maxDim) {
        int maxSide = Math.max(realW, realH);
        float scale = (maxDim > 0 && maxSide > maxDim) ? ((float) maxDim / (float) maxSide) : 1.0f;
        int ew = align16(Math.round(realW * scale));
        int eh = align16(Math.round(realH * scale));
        return new int[]{ew, eh};
    }

    private static void writeFrame(OutputStream out, byte flag, byte[] payload) throws IOException {
        int len = payload != null ? payload.length : 0;
        byte[] hdr = new byte[5];
        hdr[0] = flag;
        hdr[1] = (byte) ((len >>> 24) & 0xFF);
        hdr[2] = (byte) ((len >>> 16) & 0xFF);
        hdr[3] = (byte) ((len >>> 8) & 0xFF);
        hdr[4] = (byte) (len & 0xFF);
        out.write(hdr);
        if (len > 0) out.write(payload);
        out.flush();
    }

    private static void wakePhoneScreen(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE,
                        "TalqaPhone:ScreenWake");
                wl.acquire(3000L);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Streams hardware-encoded H.264 frames directly to the HTTP client OutputStream.
     * Automatically prompts for 1-tap MediaProjection consent on first use, then reuses it instantly!
     */
    public static void streamToClient(Context ctx, OutputStream out, int maxDim, int bitrate, int fps) {
        wakePhoneScreen(ctx);
        int clampedMaxDim = Math.max(480, Math.min(1920, maxDim > 0 ? maxDim : 1280));
        int clampedBitrate = Math.max(800_000, Math.min(16_000_000, bitrate > 0 ? bitrate : 6_000_000));
        int clampedFps = Math.max(15, Math.min(60, fps > 0 ? fps : 60));

        try {
            if (!hasActiveProjection()) {
                byte[] waitMsg = "{\"state\":\"waiting_permission\"}".getBytes(StandardCharsets.UTF_8);
                writeFrame(out, (byte) 4, waitMsg);

                synchronized (STATE_LOCK) {
                    permissionDenied = false;
                    if (!permissionPending) {
                        permissionPending = true;
                        Intent permIntent = new Intent(ctx, ScreenCapturePermissionActivity.class);
                        permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        try { ctx.startActivity(permIntent); } catch (Exception ignored) {}
                        postPermissionNotification(ctx, permIntent);
                    }
                    long deadline = System.currentTimeMillis() + 30000L;
                    while (!hasActiveProjection() && !permissionDenied && System.currentTimeMillis() < deadline) {
                        long rem = deadline - System.currentTimeMillis();
                        if (rem <= 0) break;
                        try { STATE_LOCK.wait(Math.min(rem, 500L)); } catch (InterruptedException ie) { break; }
                    }
                }
                cancelPermissionNotification(ctx);

                if (!hasActiveProjection()) {
                    synchronized (STATE_LOCK) { permissionPending = false; }
                    byte[] errMsg = (permissionDenied
                            ? "{\"state\":\"denied\"}"
                            : "{\"state\":\"timeout\"}").getBytes(StandardCharsets.UTF_8);
                    writeFrame(out, (byte) 4, errMsg);
                    return;
                }
            }

            ScreenMirrorService svc = instance;
            if (svc == null || svc.mediaProjection == null) return;

            ArrayBlockingQueue<Frame> queue = new ArrayBlockingQueue<Frame>(42);
            try {
                if (!svc.attachClientAndStart(queue, clampedMaxDim, clampedBitrate, clampedFps)) {
                    writeFrame(out, (byte) 4, "{\"state\":\"encoder_error\"}".getBytes(StandardCharsets.UTF_8));
                    return;
                }

                String metaJson = "{\"width\":" + svc.activeRealW + ",\"height\":" + svc.activeRealH
                        + ",\"encW\":" + svc.activeEncW + ",\"encH\":" + svc.activeEncH + "}";
                writeFrame(out, (byte) 3, metaJson.getBytes(StandardCharsets.UTF_8));

                byte[] cfg = svc.lastConfigNal;
                if (cfg != null && cfg.length > 0) {
                    writeFrame(out, (byte) 2, cfg);
                }
                svc.requestSyncFrame();

                long lastKeepAlive = System.currentTimeMillis();
                while (svc.mediaProjection != null && svc.activeSink == queue) {
                    Frame f = null;
                    try {
                        f = queue.poll(1500, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ie) {
                        break;
                    }
                    if (f == null) {
                        svc.checkRotationAndReconfigureIfNeeded();
                        long now = System.currentTimeMillis();
                        if (now - lastKeepAlive >= 2500L) {
                            lastKeepAlive = now;
                            writeFrame(out, (byte) 5, null);
                        }
                        continue;
                    }
                    if (svc.rotationDirty) {
                        svc.rotationDirty = false;
                        svc.checkRotationAndReconfigureIfNeeded();
                    }
                    lastKeepAlive = System.currentTimeMillis();
                    writeFrame(out, f.flag, f.data);
                }
            } finally {
                svc.detachClientAndPause(queue);
            }
        } catch (IOException ignored) {
            // Normal disconnect when PC closes screen view
        } catch (Throwable t) {
            Log.w(TAG, "streamToClient error: " + t.getMessage());
        }
    }

    public static void pauseActiveStream() {
        ScreenMirrorService svc = instance;
        if (svc != null) svc.detachClientAndPause();
    }

    public static void stopProjectionCompletely(Context ctx) {
        ScreenMirrorService svc = instance;
        if (svc != null) {
            svc.tearDownAll();
            try { svc.stopSelf(); } catch (Exception ignored) {}
        } else if (ctx != null) {
            try {
                Intent i = new Intent(ctx, ScreenMirrorService.class);
                i.setAction(ACTION_STOP_PROJECTION);
                ctx.stopService(i);
            } catch (Exception ignored) {}
        }
    }

    private static void postPermissionNotification(Context ctx, Intent permIntent) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(CH_PERM_ID, "Screen Cast Permission", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            PendingIntent pi = PendingIntent.getActivity(
                    ctx, PERM_NOTIF_ID, permIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(ctx, CH_PERM_ID)
                    : new Notification.Builder(ctx);
            Notification n = b.setContentTitle("TalqaPhone Screen Live")
                    .setContentText("Tap to allow screen mirroring to PC")
                    .setSmallIcon(R.drawable.ic_stat_talqa)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .build();
            nm.notify(PERM_NOTIF_ID, n);
        } catch (Exception ignored) {}
    }

    private static void cancelPermissionNotification(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(PERM_NOTIF_ID);
        } catch (Exception ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP_PROJECTION.equals(intent.getAction())) {
            tearDownAll();
            stopSelf();
            return START_NOT_STICKY;
        }

        // CRITICAL Android 14-16: MUST call startForeground(FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        // BEFORE calling MediaProjectionManager.getMediaProjection()!
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed: " + t.getMessage());
            notifyPermissionResult(false);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent != null && ACTION_INIT_PROJECTION.equals(intent.getAction())) {
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -999);
            Intent resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            if (resultData != null) {
                initProjection(resultCode, resultData);
            } else {
                notifyPermissionResult(false);
            }
        }
        return START_NOT_STICKY;
    }

    private void initProjection(int resultCode, Intent resultData) {
        synchronized (STATE_LOCK) {
            try {
                tearDownProjectionOnly();
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                if (mpm == null) {
                    notifyPermissionResult(false);
                    return;
                }
                MediaProjection mp = mpm.getMediaProjection(resultCode, resultData);
                if (mp == null) {
                    notifyPermissionResult(false);
                    return;
                }
                mp.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        Log.i(TAG, "MediaProjection stopped by system");
                        tearDownAll();
                        try { stopSelf(); } catch (Exception ignored) {}
                    }
                }, mainHandler);

                int[] sz = getDisplayRealSize(this);
                activeRealW = sz[0];
                activeRealH = sz[1];
                activeDpi = sz[2];
                mediaProjection = mp;
                permissionPending = false;
                permissionDenied = false;
                cancelPermissionNotification(this);
                Log.i(TAG, "MediaProjection ready (" + activeRealW + "x" + activeRealH + ")");
                STATE_LOCK.notifyAll();
            } catch (Throwable t) {
                Log.e(TAG, "initProjection error: " + t.getMessage());
                mediaProjection = null;
                notifyPermissionResult(false);
            }
        }
    }

    private synchronized boolean attachClientAndStart(ArrayBlockingQueue<Frame> sink, int maxDim, int bitrate, int fps) {
        activeSink = sink;
        activeMaxDim = maxDim;
        activeBitrate = bitrate;
        activeFps = fps;
        waitingForIdrAfterDrop = false;
        rotationDirty = false;
        return startOrReconfigureEncoder();
    }

    private synchronized void detachClientAndPause(ArrayBlockingQueue<Frame> sink) {
        if (activeSink != sink) return;
        activeSink = null;
        stopEncoderKeepProjection();
    }

    private synchronized void detachClientAndPause() {
        activeSink = null;
        stopEncoderKeepProjection();
    }

    private synchronized void checkRotationAndReconfigureIfNeeded() {
        if (!encoding || activeSink == null || mediaProjection == null) return;
        int[] sz = getDisplayRealSize(this);
        if (sz[0] != activeRealW || sz[1] != activeRealH) {
            activeRealW = sz[0];
            activeRealH = sz[1];
            activeDpi = sz[2];
            Log.i(TAG, "Screen rotated -> " + activeRealW + "x" + activeRealH);
            ArrayBlockingQueue<Frame> sink = activeSink;
            if (sink != null) {
                int[] encSz = calcEncodedSize(activeRealW, activeRealH, activeMaxDim);
                String metaJson = "{\"width\":" + activeRealW + ",\"height\":" + activeRealH
                        + ",\"encW\":" + encSz[0] + ",\"encH\":" + encSz[1] + "}";
                sink.clear();
                sink.offer(new Frame((byte) 3, metaJson.getBytes(StandardCharsets.UTF_8)));
            }
            startOrReconfigureEncoder();
        }
    }

    private synchronized boolean startOrReconfigureEncoder() {
        if (mediaProjection == null) return false;
        stopEncoderKeepProjection();

        int[] sz = getDisplayRealSize(this);
        activeRealW = sz[0];
        activeRealH = sz[1];
        activeDpi = sz[2];

        int[] encSz = calcEncodedSize(activeRealW, activeRealH, activeMaxDim);
        activeEncW = encSz[0];
        activeEncH = encSz[1];

        try {
            MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaFormat fmt = buildAvcFormat(activeEncW, activeEncH, activeBitrate, activeFps, true);
            try {
                codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } catch (Exception e1) {
                // Retry with safe baseline options if OEM codec rejects low-latency or profile keys
                codec.reset();
                MediaFormat safeFmt = buildAvcFormat(activeEncW, activeEncH, activeBitrate, activeFps, false);
                codec.configure(safeFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            }

            Surface surf = codec.createInputSurface();
            codec.start();

            if (virtualDisplay == null) {
                virtualDisplay = mediaProjection.createVirtualDisplay(
                        "TalqaScreen",
                        activeEncW,
                        activeEncH,
                        activeDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        surf,
                        null,
                        null
                );
            } else {
                virtualDisplay.resize(activeEncW, activeEncH, activeDpi);
                virtualDisplay.setSurface(surf);
            }

            encoder = codec;
            inputSurface = surf;
            lastConfigNal = null;
            encoding = true;

            final MediaCodec runCodec = codec;
            drainThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    drainEncoderLoop(runCodec);
                }
            }, "TalqaH264Drain");
            drainThread.setPriority(Thread.MAX_PRIORITY - 1);
            drainThread.setDaemon(true);
            drainThread.start();

            Log.i(TAG, "Hardware H.264 encoder started: " + activeEncW + "x" + activeEncH
                    + " @ " + activeFps + "fps, " + (activeBitrate / 1000) + "kbps");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "startOrReconfigureEncoder failed: " + t.getMessage());
            stopEncoderKeepProjection();
            return false;
        }
    }

    private MediaFormat buildAvcFormat(int w, int h, int bitrate, int fps, boolean ultraLowLatency) {
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        fmt.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
        if (ultraLowLatency) {
            fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (Build.VERSION.SDK_INT >= 30) {
                fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            }
        }
        return fmt;
    }

    private void drainEncoderLoop(MediaCodec codec) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long lastRotCheck = System.currentTimeMillis();
        while (encoding && encoder == codec) {
            try {
                int idx = codec.dequeueOutputBuffer(info, 25_000);
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    long now = System.currentTimeMillis();
                    if (now - lastRotCheck > 700L) {
                        lastRotCheck = now;
                        int[] sz = getDisplayRealSize(this);
                        if (sz[0] != activeRealW || sz[1] != activeRealH) {
                            rotationDirty = true;
                            mainHandler.post(new Runnable() {
                                @Override public void run() { checkRotationAndReconfigureIfNeeded(); }
                            });
                        }
                    }
                    continue;
                }
                if (idx < 0) continue;

                try {
                    ByteBuffer buf = codec.getOutputBuffer(idx);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        byte[] data = new byte[info.size];
                        buf.get(data);

                        boolean isCfg = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean isKey = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        byte flag = isCfg ? (byte) 2 : (isKey ? (byte) 1 : (byte) 0);
                        if (isCfg) lastConfigNal = data;

                        ArrayBlockingQueue<Frame> sink = activeSink;
                        if (sink != null) {
                            if (isCfg) {
                                sink.clear();
                                sink.offer(new Frame(flag, data));
                            } else if (waitingForIdrAfterDrop && !isKey) {
                                // Drop P-frames until IDR keyframe arrives so decoder never shows green artifacts!
                            } else {
                                if (isKey) waitingForIdrAfterDrop = false;
                                if (!sink.offer(new Frame(flag, data))) {
                                    // Network temporarily congested -> drop queued frames & wait for IDR keyframe!
                                    sink.clear();
                                    byte[] cfg = lastConfigNal;
                                    if (cfg != null) sink.offer(new Frame((byte) 2, cfg));
                                    if (isKey) {
                                        sink.offer(new Frame((byte) 1, data));
                                    } else {
                                        waitingForIdrAfterDrop = true;
                                        requestSyncFrame();
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    try { codec.releaseOutputBuffer(idx, false); } catch (Exception ignored) {}
                }
            } catch (IllegalStateException ise) {
                break;
            } catch (Throwable t) {
                if (!encoding) break;
            }
        }
    }

    public void requestSyncFrame() {
        MediaCodec c = encoder;
        if (c == null || !encoding) return;
        try {
            Bundle b = new Bundle();
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            c.setParameters(b);
        } catch (Exception ignored) {}
    }

    private synchronized void stopEncoderKeepProjection() {
        encoding = false;
        Thread dt = drainThread;
        drainThread = null;
        if (dt != null && dt != Thread.currentThread()) {
            try { dt.interrupt(); dt.join(350); } catch (Exception ignored) {}
        }
        try {
            if (virtualDisplay != null) {
                // Detach surface -> 0% GPU/CPU/battery while keeping MediaProjection + VirtualDisplay alive!
                virtualDisplay.setSurface(null);
            }
        } catch (Exception ignored) {}
        MediaCodec c = encoder;
        encoder = null;
        if (c != null) {
            try { c.stop(); } catch (Exception ignored) {}
            try { c.release(); } catch (Exception ignored) {}
        }
        Surface s = inputSurface;
        inputSurface = null;
        if (s != null) {
            try { s.release(); } catch (Exception ignored) {}
        }
    }

    private void tearDownProjectionOnly() {
        stopEncoderKeepProjection();
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Exception ignored) {}
        virtualDisplay = null;
        try { if (mediaProjection != null) mediaProjection.stop(); } catch (Exception ignored) {}
        mediaProjection = null;
    }

    private void tearDownAll() {
        activeSink = null;
        synchronized (STATE_LOCK) {
            tearDownProjectionOnly();
            STATE_LOCK.notifyAll();
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CH_ID, "TalqaPhone Screen", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("TalqaPhone Screen")
                .setContentText("Screen mirroring ready")
                .setSmallIcon(R.drawable.ic_stat_talqa)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        tearDownAll();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
