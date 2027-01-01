package com.talqaphone.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.ExifInterface;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.MediaScannerConnection;
import android.media.RingtoneManager;
import android.media.ThumbnailUtils;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.util.LruCache;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class HttpFileServer {
    private static final String TAG = "TalqaHttp";
    public static final int PORT = 8790;
    private static final String SD_ROOT = "/storage/emulated/0";
    private static final String CH_SCAN = "talqa_scan_prompt";
    private static final int MAX_LINE_LEN = 16384;
    private static final int MAX_HEADER_COUNT = 64;
    private static final long DISK_THUMB_MAX_BYTES = 80L * 1024L * 1024L;
    private static final int DISK_THUMB_MAX_FILES = 2500;

    private final Context ctx;
    private final String sdRootCanon;
    private final File diskThumbDir;
    private volatile String authToken;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final ThreadPoolExecutor pool;
    private final Object diskCacheLock = new Object();
    private long lastDiskPruneTs = 0L;

    private final LruCache<String, byte[]> thumbCache = new LruCache<String, byte[]>(20 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value.length;
        }
    };

    private final LruCache<String, byte[]> viewCache = new LruCache<String, byte[]>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value.length;
        }
    };

    private final LruCache<String, byte[]> appIconCache = new LruCache<String, byte[]>(6 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value.length;
        }
    };

    private final Object ringLock = new Object();
    private MediaPlayer ringPlayer = null;
    private volatile boolean isRinging = false;
    private int savedAlarmVol = -1;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable autoStopRingTask = new Runnable() {
        @Override public void run() { stopRingInternal(); }
    };

    private static final Semaphore VIDEO_THUMB_SEM = new Semaphore(4);
    private static final Semaphore UNAUTH_SOCK_SEM = new Semaphore(16);

    public HttpFileServer(Context context, String token) {
        this.ctx = context.getApplicationContext();
        this.authToken = token;
        String canon = SD_ROOT;
        try {
            canon = new File(SD_ROOT).getCanonicalPath();
        } catch (Exception ignored) {}
        this.sdRootCanon = canon;
        this.diskThumbDir = new File(this.ctx.getCacheDir(), "thumbs");
        if (!this.diskThumbDir.exists()) this.diskThumbDir.mkdirs();

        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                4, 64, 30L, TimeUnit.SECONDS,
                new SynchronousQueue<Runnable>(),
                new ThreadPoolExecutor.AbortPolicy());
        exec.allowCoreThreadTimeOut(true);
        this.pool = exec;
    }

    public void setToken(String token) {
        this.authToken = token;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new java.net.InetSocketAddress("0.0.0.0", PORT), 128);
        serverSocket = ss;
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket sock = serverSocket.accept();
                        try {
                            pool.execute(new Runnable() {
                                @Override
                                public void run() { handleClient(sock); }
                            });
                        } catch (RejectedExecutionException ree) {
                            try { sock.close(); } catch (Exception ignored) {}
                        }
                    } catch (Throwable t) {
                        if (running) Log.e(TAG, "Accept error: " + t.getMessage());
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }, "TalqaAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Log.i(TAG, "HTTP File Server started on port " + PORT);
    }

    public synchronized void stop() {
        running = false;
        stopRingInternal();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
        try { pool.shutdownNow(); } catch (Exception ignored) {}
    }

    public void submitTunnelClient(final Socket sock, final InputStream preIn) {
        try {
            pool.execute(new Runnable() {
                @Override
                public void run() { handleClientStream(sock, preIn); }
            });
        } catch (RejectedExecutionException ree) {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private void handleClient(Socket sock) {
        if (!UNAUTH_SOCK_SEM.tryAcquire()) {
            try { sock.close(); } catch (Exception ignored) {}
            return;
        }
        try {
            handleClientStream(sock, sock.getInputStream(), true);
        } catch (Exception e) {
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    public void handleClientStream(Socket sock, InputStream rawIn) {
        handleClientStream(sock, rawIn, false);
    }

    private void handleClientStream(Socket sock, InputStream rawIn, boolean holdsUnauthPermit) {
        try {
            try { sock.setTcpNoDelay(true); } catch (Exception ignored) {}
            try { sock.setKeepAlive(true); } catch (Exception ignored) {}
            try { sock.setSendBufferSize(524288); } catch (Exception ignored) {}
            try { sock.setReceiveBufferSize(262144); } catch (Exception ignored) {}
            BufferedInputStream in = new BufferedInputStream(rawIn, 32768);
            OutputStream out = sock.getOutputStream();

            int reqCount = 0;
            while (running && !sock.isClosed() && reqCount < 200) {
                try { sock.setSoTimeout(25000); } catch (Exception ignored) {}
                String reqLine;
                try {
                    reqLine = readLine(in);
                } catch (SocketTimeoutException ste) {
                    break;
                } catch (LineTooLongException lte) {
                    sendJson(out, 414, "{\"ok\":false,\"error\":\"Request line too long\"}", false);
                    break;
                }
                if (reqLine == null) break;
                if (reqLine.isEmpty()) continue;

                String[] parts = reqLine.split(" ");
                if (parts.length < 2) {
                    sendJson(out, 400, "{\"ok\":false,\"error\":\"Bad request\"}", false);
                    break;
                }
                String method = parts[0].toUpperCase(Locale.US);
                String rawTarget = parts[1];
                String httpVer = parts.length >= 3 ? parts[2].toUpperCase(Locale.US) : "HTTP/1.1";

                Map<String, String> headers = new HashMap<String, String>();
                String hLine;
                int hCount = 0;
                boolean headerErr = false;
                while (true) {
                    try {
                        hLine = readLine(in);
                    } catch (LineTooLongException lte) {
                        sendJson(out, 431, "{\"ok\":false,\"error\":\"Header too large\"}", false);
                        headerErr = true;
                        break;
                    }
                    if (hLine == null || hLine.isEmpty()) break;
                    if (++hCount > MAX_HEADER_COUNT) {
                        sendJson(out, 431, "{\"ok\":false,\"error\":\"Too many headers\"}", false);
                        headerErr = true;
                        break;
                    }
                    int idx = hLine.indexOf(':');
                    if (idx > 0) {
                        headers.put(hLine.substring(0, idx).trim().toLowerCase(Locale.US),
                                hLine.substring(idx + 1).trim());
                    }
                }
                if (headerErr) break;

                reqCount++;
                String connHdr = headers.get("connection");
                boolean keepAlive = !"HTTP/1.0".equals(httpVer);
                if (connHdr != null) {
                    String cl = connHdr.toLowerCase(Locale.US);
                    if (cl.contains("close")) keepAlive = false;
                    else if (cl.contains("keep-alive")) keepAlive = true;
                }
                if (reqCount >= 200) keepAlive = false;

                String path = rawTarget;
                Map<String, String> query = new HashMap<String, String>();
                int qIdx = rawTarget.indexOf('?');
                if (qIdx >= 0) {
                    path = rawTarget.substring(0, qIdx);
                    parseQuery(rawTarget.substring(qIdx + 1), query);
                }

                if ("OPTIONS".equals(method)) {
                    sendSimple(out, 204, "text/plain", new byte[0], keepAlive);
                    if (!keepAlive) break;
                    continue;
                }

                boolean authed = isTokenValid(headers.get("x-talqa-token"));
                if (authed && holdsUnauthPermit) {
                    holdsUnauthPermit = false;
                    UNAUTH_SOCK_SEM.release();
                }
                if (!"/ping".equals(path) && !authed) {
                    sendJson(out, 401, "{\"ok\":false,\"error\":\"Unauthorized\"}", false);
                    break;
                }

                try {
                    if ("GET".equals(method) && "/ping".equals(path)) {
                        handlePing(authed, out, keepAlive);
                    } else if ("GET".equals(method) && "/list".equals(path)) {
                        handleList(query.get("dir"), out, keepAlive);
                    } else if ("GET".equals(method) && "/albums".equals(path)) {
                        handleAlbums(out, keepAlive);
                    } else if ("GET".equals(method) && "/media-version".equals(path)) {
                        handleMediaVersion(out, keepAlive);
                    } else if ("GET".equals(method) && "/all-media".equals(path)) {
                        handleAllMedia(query.get("type"), out, keepAlive);
                    } else if ("GET".equals(method) && "/big-files".equals(path)) {
                        handleBigFiles("1".equals(query.get("all")), out, keepAlive);
                    } else if ("GET".equals(method) && "/duplicates".equals(path)) {
                        handleDuplicates(out, keepAlive);
                    } else if ("GET".equals(method) && "/search".equals(path)) {
                        handleSearch(query.get("q"), out, keepAlive);
                    } else if ("GET".equals(method) && "/notifications".equals(path)) {
                        handleNotifications(out, keepAlive);
                    } else if ("GET".equals(method) && "/apps".equals(path)) {
                        handleAppsList("1".equals(query.get("system")), out, keepAlive);
                    } else if ("GET".equals(method) && "/app-icon".equals(path)) {
                        handleAppIcon(query.get("pkg"), out, keepAlive);
                    } else if ("GET".equals(method) && "/app-apk".equals(path)) {
                        try { sock.setSoTimeout(120000); } catch (Exception ignored) {}
                        keepAlive = handleAppApk(query.get("pkg"), out, keepAlive);
                    } else if ("GET".equals(method) && "/thumb".equals(path)) {
                        handleThumb(query.get("path"), "1".equals(query.get("video")), out, keepAlive);
                    } else if ("GET".equals(method) && "/view".equals(path)) {
                        handleView(query.get("path"), query.get("max"), out, keepAlive);
                    } else if ("GET".equals(method) && "/screen-stream".equals(path)) {
                        try { sock.setSoTimeout(0); } catch (Exception ignored) {}
                        handleScreenStream(query, out);
                        keepAlive = false;
                    } else if ("GET".equals(method) && "/adb-check".equals(path)) {
                        handleAdbCheck(query, out, keepAlive);
                    } else if ("GET".equals(method) && "/adb-raw".equals(path)) {
                        try { sock.setSoTimeout(0); } catch (Exception ignored) {}
                        handleAdbRawBridge(sock, in, out, query);
                        keepAlive = false;
                    } else if (("GET".equals(method) || "HEAD".equals(method)) && "/file".equals(path)) {
                        try { sock.setSoTimeout(180000); } catch (Exception ignored) {}
                        boolean headOnly = "HEAD".equals(method);
                        boolean fastCloud = "1".equals(query.get("fast"));
                        keepAlive = handleFile(query.get("path"), headers.get("range"), headOnly, fastCloud, out, keepAlive);
                    } else if ("POST".equals(method) && "/upload".equals(path)) {
                        try { sock.setSoTimeout(120000); } catch (Exception ignored) {}
                        long contentLen = parseContentLength(headers.get("content-length"));
                        boolean chunked = isChunked(headers.get("transfer-encoding"));
                        keepAlive = handleUpload(query.get("dir"), query.get("name"), in, contentLen, chunked, out, keepAlive);
                    } else if ("POST".equals(method) && "/upload-chunk".equals(path)) {
                        try { sock.setSoTimeout(60000); } catch (Exception ignored) {}
                        long contentLen = parseContentLength(headers.get("content-length"));
                        keepAlive = handleUploadChunk(query, in, contentLen, out, keepAlive);
                    } else if ("POST".equals(method) && "/upload-commit".equals(path)) {
                        try { sock.setSoTimeout(30000); } catch (Exception ignored) {}
                        keepAlive = handleUploadCommit(query, out, keepAlive);
                    } else if ("POST".equals(method) && "/upload-abort".equals(path)) {
                        try { sock.setSoTimeout(15000); } catch (Exception ignored) {}
                        keepAlive = handleUploadAbort(query, out, keepAlive);
                    } else if ("POST".equals(method) && "/clip-image".equals(path)) {
                        try { sock.setSoTimeout(60000); } catch (Exception ignored) {}
                        long contentLen = parseContentLength(headers.get("content-length"));
                        keepAlive = handleClipImage(in, contentLen, headers.get("content-type"), out, keepAlive);
                    } else if ("POST".equals(method) && "/install-apk-upload".equals(path)) {
                        sendJson(out, 410, "{\"ok\":false,\"error\":\"Use PC ADB installer\"}", false);
                        keepAlive = false;
                        break;
                    } else if ("POST".equals(method)) {
                        try { sock.setSoTimeout(30000); } catch (Exception ignored) {}
                        boolean postChunked = isChunked(headers.get("transfer-encoding"));
                        long contentLen = parseContentLength(headers.get("content-length"));
                        byte[] bodyBytes;
                        if (postChunked) {
                            bodyBytes = readChunkedLimited(in, 4 * 1024 * 1024);
                            if (bodyBytes == null) {
                                sendJson(out, 413, "{\"ok\":false,\"error\":\"Payload too large\"}", false);
                                break;
                            }
                        } else {
                            if (contentLen < 0) contentLen = 0;
                            if (contentLen > 4 * 1024 * 1024) {
                                sendJson(out, 413, "{\"ok\":false,\"error\":\"Payload too large\"}", false);
                                break;
                            }
                            bodyBytes = readFixed(in, (int) contentLen);
                            if (bodyBytes.length < contentLen) {
                                sendJson(out, 400, "{\"ok\":false,\"error\":\"Truncated body\"}", false);
                                break;
                            }
                        }
                        String bodyStr = new String(bodyBytes, StandardCharsets.UTF_8);
                        JSONObject json = bodyStr.trim().isEmpty() ? new JSONObject() : new JSONObject(bodyStr);

                        if ("/delete".equals(path)) handleDelete(json, out, keepAlive);
                        else if ("/rename".equals(path)) handleRename(json, out, keepAlive);
                        else if ("/mkdir".equals(path)) handleMkdir(json, out, keepAlive);
                        else if ("/move".equals(path)) handleMove(json, out, keepAlive);
                        else if ("/copy".equals(path)) handleCopy(json, out, keepAlive);
                        else if ("/clip".equals(path)) handleClip(json, out, keepAlive);
                        else if ("/clip-text".equals(path)) handleClipText(json, out, keepAlive);
                        else if ("/scan-doc".equals(path)) handleScanDoc(json, out, keepAlive);
                        else if ("/scan-cancel".equals(path)) handleScanCancel(out, keepAlive);
                        else if ("/phone-control".equals(path)) handlePhoneControl(json, out, keepAlive);
                        else if ("/open-url".equals(path)) handleOpenUrl(json, out, keepAlive);
                        else if ("/notif-reply".equals(path)) handleNotifReply(json, out, keepAlive);
                        else if ("/notif-dismiss".equals(path)) handleNotifDismiss(json, out, keepAlive);
                        else if ("/notif-clear-all".equals(path)) handleNotifClearAll(out, keepAlive);
                        else if ("/notif-open-settings".equals(path)) handleNotifOpenSettings(out, keepAlive);
                        else if ("/install-apk".equals(path)) sendJson(out, 410, "{\"ok\":false,\"error\":\"Use PC ADB installer\"}", keepAlive);
                        else if ("/screen-input".equals(path)) handleScreenInput(json, out, keepAlive);
                        else if ("/screen-stop".equals(path)) {
                            if ("1".equals(query.get("release"))) {
                                ScreenMirrorService.stopProjectionCompletely(ctx);
                            } else {
                                ScreenMirrorService.pauseActiveStream();
                            }
                            sendJson(out, 200, "{\"ok\":true}", keepAlive);
                        }
                        else if ("/disconnect".equals(path)) {
                            handleDisconnect(out);
                            keepAlive = false;
                        } else {
                            sendJson(out, 404, "{\"ok\":false,\"error\":\"Not found\"}", keepAlive);
                        }
                    } else {
                        sendJson(out, 404, "{\"ok\":false,\"error\":\"Not found\"}", keepAlive);
                    }
                } catch (Throwable reqErr) {
                    Log.w(TAG, "Req error (" + path + "): " + reqErr.getMessage());
                    try {
                        sendJson(out, 500, "{\"ok\":false,\"error\":\"Internal error\"}", false);
                    } catch (Exception ignored) {}
                    break;
                }

                if (!keepAlive) break;
            }
        } catch (Exception e) {
            Log.w(TAG, "Client err: " + e.getMessage());
        } finally {
            if (holdsUnauthPermit) UNAUTH_SOCK_SEM.release();
            try { sock.close(); } catch (Exception ignored) {}
        }
    }

    private boolean isTokenValid(String hdrTok) {
        String tok = authToken;
        if (tok == null || tok.isEmpty() || hdrTok == null || hdrTok.isEmpty()) return false;
        return MessageDigest.isEqual(
                tok.getBytes(StandardCharsets.UTF_8),
                hdrTok.getBytes(StandardCharsets.UTF_8));
    }

    private static long parseContentLength(String s) {
        if (s == null || s.trim().isEmpty()) return -1L;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return -1L; }
    }

    private static boolean isChunked(String te) {
        return te != null && te.toLowerCase(Locale.US).contains("chunked");
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null || s.trim().isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private byte[] readChunkedLimited(BufferedInputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(1024);
        byte[] buf = new byte[8192];
        while (true) {
            String szLine = readLine(in);
            if (szLine == null) return baos.toByteArray();
            int semi = szLine.indexOf(';');
            if (semi >= 0) szLine = szLine.substring(0, semi);
            szLine = szLine.trim();
            if (szLine.isEmpty()) continue;
            long chunkSz = Long.parseLong(szLine, 16);
            if (chunkSz < 0 || chunkSz > maxBytes) return null;
            if (chunkSz == 0) {
                String tr;
                while ((tr = readLine(in)) != null && !tr.isEmpty()) {}
                return baos.toByteArray();
            }
            if (baos.size() + chunkSz > maxBytes) return null;
            long rem = chunkSz;
            while (rem > 0) {
                int rd = in.read(buf, 0, (int) Math.min(buf.length, rem));
                if (rd <= 0) return baos.toByteArray();
                baos.write(buf, 0, rd);
                rem -= rd;
            }
            readLine(in);
        }
    }

    private void handleAdbCheck(Map<String, String> query, OutputStream out, boolean keepAlive) throws Exception {
        int port = parseIntSafe(query.get("port"), 5555);
        if (port < 5555 || port > 5585) port = 5555;
        boolean open = false;
        Socket probe = null;
        try {
            probe = new Socket();
            probe.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1200);
            open = true;
        } catch (Exception ignored) {
        } finally {
            if (probe != null) try { probe.close(); } catch (Exception ignored) {}
        }
        sendJson(out, 200, "{\"ok\":true,\"adbTcpReady\":" + (open ? "true" : "false") + ",\"port\":" + port + "}", keepAlive);
    }

    private void handleAdbRawBridge(final Socket clientSock, final BufferedInputStream clientIn, final OutputStream clientOut, Map<String, String> query) throws Exception {
        int port = parseIntSafe(query.get("port"), 5555);
        if (port < 5555 || port > 5585) port = 5555;
        final Socket adbSock = new Socket();
        try {
            adbSock.setTcpNoDelay(true);
            try { adbSock.setSendBufferSize(524288); } catch (Exception ignored) {}
            try { adbSock.setReceiveBufferSize(524288); } catch (Exception ignored) {}
            adbSock.connect(new java.net.InetSocketAddress("127.0.0.1", port), 2500);
            adbSock.setSoTimeout(0);
        } catch (Exception e) {
            try { adbSock.close(); } catch (Exception ignored) {}
            sendJson(clientOut, 503, "{\"ok\":false,\"code\":\"ADB_TCP_OFF\",\"error\":\"ADB TCP port " + port + " is not listening\"}", false);
            return;
        }

        try {
            try { clientSock.setTcpNoDelay(true); } catch (Exception ignored) {}
            try { clientSock.setSoTimeout(0); } catch (Exception ignored) {}
            String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: talqa-adb\r\n"
                    + "Connection: Upgrade\r\n\r\n";
            clientOut.write(resp.getBytes(StandardCharsets.US_ASCII));
            clientOut.flush();

            final InputStream adbIn = adbSock.getInputStream();
            final OutputStream adbOut = adbSock.getOutputStream();

            Thread up = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] buf = new byte[65536];
                    try {
                        int n;
                        while ((n = clientIn.read(buf)) > 0) {
                            adbOut.write(buf, 0, n);
                            adbOut.flush();
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try { adbSock.shutdownOutput(); } catch (Exception ignored) {}
                        try { adbSock.close(); } catch (Exception ignored) {}
                    }
                }
            }, "TalqaAdbUp");
            up.setPriority(Thread.MAX_PRIORITY - 1);
            up.setDaemon(true);
            up.start();

            byte[] downBuf = new byte[65536];
            int n;
            while ((n = adbIn.read(downBuf)) > 0) {
                clientOut.write(downBuf, 0, n);
                clientOut.flush();
            }
        } catch (Exception ignored) {
        } finally {
            try { adbSock.close(); } catch (Exception ignored) {}
            try { clientSock.close(); } catch (Exception ignored) {}
        }
    }

    private void handleScreenStream(Map<String, String> query, OutputStream out) throws Exception {
        int maxDim = parseIntSafe(query.get("maxDim"), 1280);
        int bitrate = parseIntSafe(query.get("bitrate"), 6000000);
        int fps = parseIntSafe(query.get("fps"), 60);
        int[] sz = ScreenMirrorService.getDisplayRealSize(ctx);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "X-Screen-Width: " + sz[0] + "\r\n"
                + "X-Screen-Height: " + sz[1] + "\r\n"
                + "X-Control-Ready: 0\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        ScreenMirrorService.streamToClient(ctx, out, maxDim, bitrate, fps);
    }

    private void handleScreenInput(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONObject resp = new JSONObject();
        resp.put("ok", false);
        resp.put("controlReady", false);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handlePing(boolean authed, OutputStream out, boolean keepAlive) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("ok", true);
        obj.put("app", "TalqaPhone");
        int vc = 84;
        String vn = "2.8.0";
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            vc = pi.versionCode;
            if (pi.versionName != null) vn = pi.versionName;
        } catch (Exception ignored) {}
        obj.put("versionCode", vc);
        obj.put("versionName", vn);
        if (authed) {
            obj.put("name", Build.MODEL);
            obj.put("brand", Build.MANUFACTURER);
            obj.put("sdk", Build.VERSION.SDK_INT);
            try {
                StatFs sf = new StatFs(SD_ROOT);
                long total = sf.getTotalBytes();
                long free = sf.getAvailableBytes();
                obj.put("totalBytes", total);
                obj.put("freeBytes", free);
                obj.put("usedBytes", Math.max(0L, total - free));
            } catch (Exception ignored) {}
            try {
                Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (bat != null) {
                    int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                    int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    int pct = (lvl >= 0 && scale > 0) ? Math.round((lvl * 100f) / scale) : -1;
                    boolean chg = (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL);
                    if (pct >= 0) obj.put("batteryPct", pct);
                    obj.put("charging", chg);
                }
            } catch (Exception ignored) {}
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int maxV = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int curV = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    if (maxV > 0) obj.put("volumePct", Math.round((curV * 100f) / maxV));
                }
            } catch (Exception ignored) {}
            populateMediaStateJson(obj);
            obj.put("ringing", isRinging);
            obj.put("notifEnabled", false);
        }
        sendJson(out, 200, obj.toString(), keepAlive);
    }

    private MediaController getActiveMediaController() {
        return null;
    }

    private void populateMediaStateJson(JSONObject obj) {
        boolean playing = false;
        String title = "";
        String artist = "";
        String appName = "";
        try {
            MediaController mc = getActiveMediaController();
            if (mc != null) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps != null) {
                    int st = ps.getState();
                    playing = (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING);
                }
                MediaMetadata mm = mc.getMetadata();
                if (mm != null) {
                    String t = mm.getString(MediaMetadata.METADATA_KEY_TITLE);
                    if (t == null || t.isEmpty()) t = mm.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                    String a = mm.getString(MediaMetadata.METADATA_KEY_ARTIST);
                    if (a == null || a.isEmpty()) a = mm.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                    if (a == null || a.isEmpty()) a = mm.getString(MediaMetadata.METADATA_KEY_AUTHOR);
                    if (t != null) title = t.trim();
                    if (a != null) artist = a.trim();
                }
                String pkg = mc.getPackageName();
                if (pkg != null && !pkg.isEmpty()) {
                    try {
                        PackageManager pm = ctx.getPackageManager();
                        CharSequence lbl = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                        if (lbl != null) appName = lbl.toString();
                    } catch (Exception ignored) { appName = pkg; }
                }
            } else if (!TalqaServerService.isKeepAliveAudioActive()) {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) playing = am.isMusicActive();
            }
        } catch (Exception ignored) {}
        try {
            obj.put("mediaPlaying", playing);
            obj.put("mediaTitle", title);
            obj.put("mediaArtist", artist);
            obj.put("mediaApp", appName);
        } catch (Exception ignored) {}
    }

    // ==================== UNIVERSAL ALL-FILE DUPLICATE FINDER ====================
    private String fullSha256(File f) {
        FileInputStream fis = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            fis = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int rd;
            while ((rd = fis.read(buf)) > 0) md.update(buf, 0, rd);
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
    }

    private String fastFileFingerprint(File f, long len) {
        RandomAccessFile raf = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Long.toString(len).getBytes(StandardCharsets.US_ASCII));
            raf = new RandomAccessFile(f, "r");
            byte[] buf = new byte[65536];
            if (len <= 262144L) {
                int rd;
                while ((rd = raf.read(buf)) > 0) md.update(buf, 0, rd);
            } else {
                // Head 64KB + Middle 64KB + Tail 64KB -> ultra-fast even for multi-GB videos!
                int rd1 = raf.read(buf, 0, buf.length);
                if (rd1 > 0) md.update(buf, 0, rd1);
                long mid = Math.max(0L, (len / 2L) - 32768L);
                raf.seek(mid);
                int rd2 = raf.read(buf, 0, buf.length);
                if (rd2 > 0) md.update(buf, 0, rd2);
                long tail = Math.max(0L, len - 65536L);
                raf.seek(tail);
                int rd3 = raf.read(buf, 0, buf.length);
                if (rd3 > 0) md.update(buf, 0, rd3);
            }
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (raf != null) try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private int duplicateKeepScore(File f) {
        String p = f.getAbsolutePath().toLowerCase(Locale.US);
        int score = 0;
        if (p.contains("/dcim/camera")) score += 50;
        else if (p.contains("/dcim/")) score += 35;
        else if (p.contains("/music/") || p.contains("/movies/") || p.contains("/documents/")) score += 30;
        else if (p.contains("/pictures/")) score += 25;
        if (p.contains("/sent/") || p.contains("/whatsapp/") || p.contains("/download/")) score -= 15;
        String nm = f.getName().toLowerCase(Locale.US);
        if (nm.contains("copy") || nm.contains("(1)") || nm.contains("(2)") || nm.contains(" - ")) score -= 25;
        return score;
    }

    private void handleDuplicates(OutputStream out, boolean keepAlive) throws Exception {
        final HashMap<Long, ArrayList<File>> bySize = new HashMap<Long, ArrayList<File>>();
        File root = new File(SD_ROOT);
        ArrayDeque<File> q = new ArrayDeque<File>();
        q.add(root);
        int dirsVisited = 0;
        int filesSeen = 0;
        while (!q.isEmpty() && dirsVisited < 3500 && filesSeen < 45000) {
            File dir = q.poll();
            dirsVisited++;
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File f : children) {
                String fn = f.getName();
                if (fn.startsWith(".")) continue;
                String low = fn.toLowerCase(Locale.US);
                if (f.isDirectory()) {
                    if (low.equals("android")) {
                        File mediaDir = new File(f, "media");
                        if (mediaDir.exists() && mediaDir.isDirectory()) q.add(mediaDir);
                    } else if (!low.equals("cache") && !low.equals("thumbnails") && !low.equals("lost.dir") && !low.equals(".trash")) {
                        q.add(f);
                    }
                } else if (f.isFile()) {
                    long sz = f.length();
                    if (sz < 10240L) continue; // ignore tiny <10KB system/meta files
                    filesSeen++;
                    ArrayList<File> bucket = bySize.get(sz);
                    if (bucket == null) {
                        bucket = new ArrayList<File>(2);
                        bySize.put(sz, bucket);
                    }
                    bucket.add(f);
                }
            }
        }

        // Only hash size-collision buckets (extremely fast!)
        ArrayList<JSONObject> groups = new ArrayList<JSONObject>();
        long totalReclaimBytes = 0L;
        int totalExtraFiles = 0;

        for (Map.Entry<Long, ArrayList<File>> entry : bySize.entrySet()) {
            ArrayList<File> bucket = entry.getValue();
            if (bucket.size() < 2) continue;
            long sz = entry.getKey();
            HashMap<String, ArrayList<File>> byHash = new HashMap<String, ArrayList<File>>();
            for (File f : bucket) {
                String fp = fastFileFingerprint(f, sz);
                if (fp == null) continue;
                ArrayList<File> hb = byHash.get(fp);
                if (hb == null) {
                    hb = new ArrayList<File>(2);
                    byHash.put(fp, hb);
                }
                hb.add(f);
            }
            for (Map.Entry<String, ArrayList<File>> he : byHash.entrySet()) {
                ArrayList<File> candFiles = he.getValue();
                if (candFiles.size() < 2) continue;
                HashMap<String, ArrayList<File>> byFullHash = new HashMap<String, ArrayList<File>>();
                for (File f : candFiles) {
                    String fh = fullSha256(f);
                    if (fh == null) continue;
                    ArrayList<File> fb = byFullHash.get(fh);
                    if (fb == null) {
                        fb = new ArrayList<File>(2);
                        byFullHash.put(fh, fb);
                    }
                    fb.add(f);
                }
                for (Map.Entry<String, ArrayList<File>> fhe : byFullHash.entrySet()) {
                ArrayList<File> dupFiles = fhe.getValue();
                if (dupFiles.size() < 2) continue;
                Collections.sort(dupFiles, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        int sDiff = duplicateKeepScore(b) - duplicateKeepScore(a);
                        if (sDiff != 0) return sDiff;
                        return Long.compare(a.lastModified(), b.lastModified()); // keep oldest original
                    }
                });
                JSONArray fArr = new JSONArray();
                String bestPath = toSdPath(dupFiles.get(0));
                String primaryCat = "misc";
                for (int i = 0; i < dupFiles.size(); i++) {
                    File f = dupFiles.get(i);
                    String sdPath = toSdPath(f);
                    String fn = f.getName();
                    String low = fn.toLowerCase(Locale.US);
                    boolean isImg = isMediaImg(low);
                    boolean isVid = isMediaVid(low);
                    String dirName = f.getParentFile() != null ? f.getParentFile().getName() : "";
                    JSONObject fo = new JSONObject();
                    fo.put("name", fn);
                    fo.put("path", sdPath);
                    fo.put("dir", dirName);
                    fo.put("size", sz);
                    fo.put("mtime", f.lastModified() / 1000L);
                    fo.put("isImage", isImg);
                    fo.put("isVideo", isVid);
                    fo.put("ext", low.contains(".") ? low.substring(low.lastIndexOf('.')) : "");
                    fArr.put(fo);
                    if (i == 0) {
                        if (isVid) primaryCat = "video";
                        else if (isImg) primaryCat = "image";
                        else if (low.endsWith(".mp3") || low.endsWith(".m4a") || low.endsWith(".wav") || low.endsWith(".ogg") || low.endsWith(".opus") || low.endsWith(".aac") || low.endsWith(".flac") || low.endsWith(".amr")) primaryCat = "audio";
                        else if (low.endsWith(".apk") || low.endsWith(".xapk") || low.endsWith(".zip") || low.endsWith(".rar") || low.endsWith(".7z")) primaryCat = "app";
                        else if (low.endsWith(".pdf") || low.endsWith(".doc") || low.endsWith(".docx") || low.endsWith(".xls") || low.endsWith(".xlsx") || low.endsWith(".ppt") || low.endsWith(".pptx") || low.endsWith(".txt") || low.endsWith(".xml") || low.endsWith(".json") || low.endsWith(".csv") || low.endsWith(".epub")) primaryCat = "doc";
                        else primaryCat = "misc";
                    }
                }
                long wasted = sz * (dupFiles.size() - 1);
                totalReclaimBytes += wasted;
                totalExtraFiles += (dupFiles.size() - 1);

                JSONObject g = new JSONObject();
                g.put("id", fhe.getKey().substring(0, 12));
                g.put("exact", true);
                g.put("cat", primaryCat);
                g.put("bestPath", bestPath);
                g.put("fileSize", sz);
                g.put("wastedBytes", wasted);
                g.put("files", fArr);
                groups.add(g);
                }
            }
        }

        Collections.sort(groups, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(b.optLong("wastedBytes", 0L), a.optLong("wastedBytes", 0L));
            }
        });

        JSONArray gArr = new JSONArray();
        for (JSONObject g : groups) gArr.put(g);
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("scannedFiles", filesSeen);
        resp.put("groupCount", groups.size());
        resp.put("extraCount", totalExtraFiles);
        resp.put("reclaimBytes", totalReclaimBytes);
        resp.put("groups", gArr);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    // ==================== LIVE NOTIFICATIONS ====================
    private void handleNotifications(OutputStream out, boolean keepAlive) throws Exception {
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("enabled", false);
        resp.put("items", new JSONArray());
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handleNotifReply(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONObject resp = new JSONObject();
        resp.put("ok", false);
        resp.put("error", "Notifications listener disabled");
        sendJson(out, 400, resp.toString(), keepAlive);
    }

    private void handleNotifDismiss(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONObject resp = new JSONObject();
        resp.put("ok", false);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handleNotifClearAll(OutputStream out, boolean keepAlive) throws Exception {
        JSONObject resp = new JSONObject();
        resp.put("ok", false);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handleNotifOpenSettings(OutputStream out, boolean keepAlive) throws Exception {
        sendJson(out, 200, "{\"ok\":false,\"error\":\"Notifications listener disabled\"}", keepAlive);
    }

    // ==================== PHONE CONTROLS & RING MY PHONE ====================
    private void handlePhoneControl(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        String action = json.optString("action", "");
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        MediaController mc = getActiveMediaController();
        boolean ok = true;
        boolean didMediaCmd = false;
        if ("media_play_pause".equals(action)) {
            didMediaCmd = true;
            if (mc != null) {
                PlaybackState ps = mc.getPlaybackState();
                boolean isPl = ps != null && (ps.getState() == PlaybackState.STATE_PLAYING || ps.getState() == PlaybackState.STATE_BUFFERING);
                if (isPl) mc.getTransportControls().pause();
                else mc.getTransportControls().play();
            } else if (am != null) {
                dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
            }
        } else if ("media_next".equals(action)) {
            didMediaCmd = true;
            if (mc != null) mc.getTransportControls().skipToNext();
            else if (am != null) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT);
        } else if ("media_prev".equals(action)) {
            didMediaCmd = true;
            if (mc != null) mc.getTransportControls().skipToPrevious();
            else if (am != null) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        } else if ("vol_up".equals(action) && am != null) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
        } else if ("vol_down".equals(action) && am != null) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
        } else if ("vol_mute".equals(action) && am != null) {
            if (Build.VERSION.SDK_INT >= 23) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
            } else {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
            }
        } else if ("ring_start".equals(action)) {
            startRingInternal();
        } else if ("ring_stop".equals(action)) {
            stopRingInternal();
        } else {
            ok = false;
        }
        if (didMediaCmd) {
            try { Thread.sleep(160); } catch (Exception ignored) {}
        }
        JSONObject resp = new JSONObject();
        resp.put("ok", ok);
        resp.put("ringing", isRinging);
        if (am != null) {
            int maxV = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int curV = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (maxV > 0) resp.put("volumePct", Math.round((curV * 100f) / maxV));
        }
        populateMediaStateJson(resp);
        sendJson(out, ok ? 200 : 400, resp.toString(), keepAlive);
    }

    private void dispatchMediaKey(AudioManager am, int keyCode) {
        long now = android.os.SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0));
    }

    private void startRingInternal() {
        synchronized (ringLock) {
            stopRingInternalLocked();
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    savedAlarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM);
                    int maxA = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                    am.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, maxA), 0);
                }
                Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                MediaPlayer mp = new MediaPlayer();
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                mp.setDataSource(ctx, uri);
                mp.setLooping(true);
                mp.prepare();
                mp.start();
                ringPlayer = mp;
                isRinging = true;
                mainHandler.removeCallbacks(autoStopRingTask);
                mainHandler.postDelayed(autoStopRingTask, 25000L);
            } catch (Exception e) {
                Log.w(TAG, "startRing failed: " + e.getMessage());
                stopRingInternalLocked();
            }
        }
    }

    private void stopRingInternal() {
        synchronized (ringLock) {
            stopRingInternalLocked();
        }
    }

    private void stopRingInternalLocked() {
        mainHandler.removeCallbacks(autoStopRingTask);
        isRinging = false;
        if (ringPlayer != null) {
            try { ringPlayer.stop(); } catch (Exception ignored) {}
            try { ringPlayer.release(); } catch (Exception ignored) {}
            ringPlayer = null;
        }
        if (savedAlarmVol >= 0) {
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVol, 0);
            } catch (Exception ignored) {}
            savedAlarmVol = -1;
        }
    }

    // ==================== OPEN URL ON PHONE ====================
    private void handleOpenUrl(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        String url = json.optString("url", "").trim();
        if (url.isEmpty()) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Missing url\"}", keepAlive);
            return;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("tel:") && !url.startsWith("mailto:")) {
            url = "https://" + url;
        }
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            sendJson(out, 200, "{\"ok\":true}", keepAlive);
        } catch (Exception e) {
            sendJson(out, 500, "{\"ok\":false,\"error\":\"Cannot open link\"}", keepAlive);
        }
    }

    // ==================== APPS / APK MANAGER ====================
    private void handleAppsList(boolean includeSystem, OutputStream out, boolean keepAlive) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        Intent launchIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(launchIntent, 0);
        HashSet<String> seen = new HashSet<String>();
        ArrayList<JSONObject> list = new ArrayList<JSONObject>();
        if (resolved != null) {
            for (ResolveInfo ri : resolved) {
                if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                String pkgName = ri.activityInfo.packageName;
                if (!seen.add(pkgName)) continue;
                PackageInfo pi;
                try {
                    pi = pm.getPackageInfo(pkgName, 0);
                } catch (Exception ignored) {
                    continue;
                }
                if (pi == null || pi.applicationInfo == null) continue;
                ApplicationInfo ai = pi.applicationInfo;
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean isUpdatedSys = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (!includeSystem && isSys && !isUpdatedSys) continue;
                if (ai.sourceDir == null || ai.sourceDir.isEmpty()) continue;
                File apkFile = new File(ai.sourceDir);
                if (!apkFile.exists()) continue;
                CharSequence lblCs = pm.getApplicationLabel(ai);
                String label = (lblCs != null && lblCs.length() > 0) ? lblCs.toString() : pi.packageName;
                JSONObject o = new JSONObject();
                o.put("pkg", pi.packageName);
                o.put("label", label);
                o.put("versionName", pi.versionName != null ? pi.versionName : "");
                o.put("versionCode", pi.versionCode);
                o.put("size", apkFile.length());
                o.put("installedAt", pi.firstInstallTime);
                o.put("updatedAt", pi.lastUpdateTime);
                o.put("isSystem", isSys && !isUpdatedSys);
                list.add(o);
            }
        }
        Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return a.optString("label", "").compareToIgnoreCase(b.optString("label", ""));
            }
        });
        JSONArray arr = new JSONArray();
        for (JSONObject o : list) arr.put(o);
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("count", list.size());
        resp.put("apps", arr);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handleAppIcon(String pkg, OutputStream out, boolean keepAlive) throws Exception {
        if (pkg == null || pkg.trim().isEmpty()) {
            sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
            return;
        }
        byte[] cached = appIconCache.get(pkg);
        if (cached != null) {
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: " + cached.length
                    + "\r\nCache-Control: public, max-age=86400\r\nConnection: "
                    + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.write(cached);
            out.flush();
            return;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            Drawable dr = pm.getApplicationIcon(pkg);
            int sz = 96;
            Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            dr.setBounds(0, 0, sz, sz);
            dr.draw(c);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
            bmp.compress(Bitmap.CompressFormat.PNG, 92, baos);
            bmp.recycle();
            byte[] png = baos.toByteArray();
            appIconCache.put(pkg, png);
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: " + png.length
                    + "\r\nCache-Control: public, max-age=86400\r\nConnection: "
                    + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.write(png);
            out.flush();
        } catch (Exception e) {
            sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
        }
    }

    private boolean handleAppApk(String pkg, OutputStream out, boolean keepAlive) throws Exception {
        if (pkg == null || pkg.trim().isEmpty()) {
            sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
            return keepAlive;
        }
        boolean headersSent = false;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            File apk = new File(ai.sourceDir);
            if (!apk.exists() || !apk.isFile()) {
                sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
                return keepAlive;
            }
            long total = apk.length();
            String safeName = pkg.replaceAll("[^a-zA-Z0-9._-]", "_") + ".apk";
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\n"
                    + "Content-Disposition: attachment; filename=\"" + safeName + "\"\r\n"
                    + "Content-Length: " + total + "\r\nConnection: "
                    + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            headersSent = true;
            FileInputStream fis = new FileInputStream(apk);
            long sent = 0;
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    sent += n;
                }
            } finally {
                try { fis.close(); } catch (Exception ignored) {}
            }
            out.flush();
            return keepAlive && sent == total;
        } catch (Exception e) {
            if (!headersSent) {
                sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
                return keepAlive;
            }
            return false;
        }
    }

    private File resolveSdFile(String p) {
        if (p == null) return null;
        String norm = p.trim().replace('\\', '/');
        if (norm.isEmpty() || norm.indexOf('\0') >= 0) return null;
        if (norm.equals("/sdcard") || norm.equals("/sdcard/")) {
            norm = SD_ROOT;
        } else if (norm.startsWith("/sdcard/")) {
            norm = SD_ROOT + "/" + norm.substring(8);
        } else if (!norm.equals(sdRootCanon) && !norm.startsWith(sdRootCanon + "/")
                && !norm.equals(SD_ROOT) && !norm.startsWith(SD_ROOT + "/")) {
            return null;
        }
        try {
            File f = new File(norm).getCanonicalFile();
            String fPath = f.getPath();
            if (fPath.equals(sdRootCanon) || fPath.startsWith(sdRootCanon + File.separator)) {
                return f;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private boolean isSdRoot(File f) {
        if (f == null) return false;
        try {
            return f.getCanonicalPath().equals(sdRootCanon);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isValidEntryName(String name) {
        if (name == null) return false;
        String t = name.trim();
        if (t.isEmpty() || ".".equals(t) || "..".equals(t)) return false;
        return t.indexOf('/') < 0 && t.indexOf('\\') < 0 && t.indexOf('\0') < 0;
    }

    private String toSdPath(File f) {
        String abs = f.getAbsolutePath();
        if (abs.equals(SD_ROOT) || abs.equals(sdRootCanon)) return "/sdcard";
        if (abs.startsWith(SD_ROOT + "/")) return "/sdcard/" + abs.substring(SD_ROOT.length() + 1);
        if (abs.startsWith(sdRootCanon + File.separator)) {
            return "/sdcard/" + abs.substring(sdRootCanon.length() + 1).replace(File.separatorChar, '/');
        }
        return abs;
    }

    private String toSdPathFromRaw(String fp) {
        if (fp == null) return "";
        if (fp.equals(SD_ROOT) || fp.equals(sdRootCanon)) return "/sdcard";
        if (fp.startsWith(SD_ROOT + "/")) return "/sdcard/" + fp.substring(SD_ROOT.length() + 1);
        if (fp.startsWith(sdRootCanon + "/")) return "/sdcard/" + fp.substring(sdRootCanon.length() + 1);
        return fp;
    }

    private Map<String, Integer> queryVideoDurationsForDir(File dir) {
        Map<String, Integer> map = new HashMap<String, Integer>();
        Cursor c = null;
        try {
            String dirAbs = dir.getAbsolutePath();
            String likeArg = dirAbs.endsWith("/") ? (dirAbs + "%") : (dirAbs + "/%");
            c = ctx.getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATA},
                    MediaStore.Video.Media.DATA + " LIKE ?",
                    new String[]{likeArg},
                    null
            );
            if (c != null) {
                while (c.moveToNext()) {
                    String data = c.getString(2);
                    if (data != null) {
                        File parent = new File(data).getParentFile();
                        if (parent == null || !parent.getAbsolutePath().equals(dirAbs)) continue;
                    }
                    String name = c.getString(0);
                    long durMs = c.getLong(1);
                    if (name != null && durMs > 0) {
                        map.put(name, (int) Math.round(durMs / 1000.0));
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return map;
    }

    private String classifyKind(String name, boolean isDir) {
        if (isDir) return "dir";
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot).toLowerCase(Locale.US) : "";
        if (ext.equals(".jpg") || ext.equals(".jpeg") || ext.equals(".png") || ext.equals(".webp") || ext.equals(".gif") || ext.equals(".heic")) return "image";
        if (ext.equals(".mp4") || ext.equals(".mkv") || ext.equals(".mov") || ext.equals(".webm") || ext.equals(".avi") || ext.equals(".3gp")) return "video";
        if (ext.equals(".mp3") || ext.equals(".wav") || ext.equals(".m4a") || ext.equals(".ogg") || ext.equals(".aac")) return "audio";
        if (ext.equals(".pdf")) return "pdf";
        return "file";
    }

    private boolean isMediaImg(String low) {
        return low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png")
                || low.endsWith(".webp") || low.endsWith(".heic") || low.endsWith(".gif");
    }

    private boolean isMediaVid(String low) {
        return low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".mkv")
                || low.endsWith(".webm") || low.endsWith(".avi") || low.endsWith(".3gp");
    }

    private void handleBigFiles(boolean allFiles, OutputStream out, boolean keepAlive) throws Exception {
        final ArrayList<JSONObject> list = new ArrayList<JSONObject>();
        long minBytes = allFiles ? 1L : (512L * 1024L);
        int maxFiles = allFiles ? 25000 : 400;

        if (allFiles) {
            File root = new File(SD_ROOT);
            ArrayDeque<File> q = new ArrayDeque<File>();
            q.add(root);
            int dirsVisited = 0;
            while (!q.isEmpty() && dirsVisited < 3000 && list.size() < maxFiles) {
                File dir = q.poll();
                dirsVisited++;
                File[] children = dir.listFiles();
                if (children == null) continue;
                for (File f : children) {
                    String fn = f.getName();
                    if (fn.startsWith(".")) continue;
                    String low = fn.toLowerCase(Locale.US);
                    if (f.isDirectory()) {
                        if (low.equals("android")) {
                            File mediaDir = new File(f, "media");
                            if (mediaDir.exists() && mediaDir.isDirectory()) q.add(mediaDir);
                        } else if (!low.equals("cache") && !low.equals("thumbnails") && !low.equals("lost.dir")) {
                            q.add(f);
                        }
                    } else {
                        long sz = f.length();
                        if (sz >= minBytes) {
                            JSONObject item = new JSONObject();
                            item.put("name", fn);
                            item.put("path", toSdPath(f));
                            item.put("size", sz);
                            item.put("mtime", f.lastModified());
                            item.put("isVideo", isMediaVid(low));
                            item.put("isImage", isMediaImg(low));
                            list.add(item);
                            if (list.size() >= maxFiles) break;
                        }
                    }
                }
            }
            Collections.sort(list, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return Long.compare(b.optLong("size", 0L), a.optLong("size", 0L));
                }
            });
            JSONArray arr = new JSONArray();
            for (int i = 0; i < list.size(); i++) arr.put(list.get(i));
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("fullScan", true);
            res.put("files", arr);
            sendJson(out, 200, res.toString(), keepAlive);
            return;
        }

        // Fast MediaStore SQLite query first
        Cursor c = null;
        try {
            String[] proj = {
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            };
            String sel = MediaStore.Files.FileColumns.SIZE + ">=?";
            String[] args = { String.valueOf(minBytes) };
            if (Build.VERSION.SDK_INT >= 30) {
                Bundle qArgs = new Bundle();
                qArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel);
                qArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
                qArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.Files.FileColumns.SIZE + " DESC");
                qArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, 600);
                c = ctx.getContentResolver().query(MediaStore.Files.getContentUri("external"), proj, qArgs, null);
            } else {
                c = ctx.getContentResolver().query(
                        MediaStore.Files.getContentUri("external"),
                        proj, sel, args,
                        MediaStore.Files.FileColumns.SIZE + " DESC LIMIT 600");
            }
            if (c != null) {
                while (c.moveToNext() && list.size() < 400) {
                    String fp = c.getString(0);
                    if (fp == null || fp.contains("/.")) continue;
                    String lowFp = fp.toLowerCase(Locale.US);
                    if (lowFp.contains("/thumbnails/") || lowFp.contains("/cache/")) continue;
                    File f = new File(fp);
                    if (!f.exists() || !f.isFile()) continue;
                    String fn = c.getString(1);
                    if (fn == null || fn.isEmpty()) fn = f.getName();
                    if (fn.startsWith(".")) continue;
                    String low = fn.toLowerCase(Locale.US);
                    long sz = c.getLong(2);
                    if (sz < minBytes) sz = f.length();
                    if (sz < minBytes) continue;
                    long mtime = c.getLong(3) * 1000L;
                    if (mtime <= 0) mtime = f.lastModified();
                    JSONObject item = new JSONObject();
                    item.put("name", fn);
                    item.put("path", toSdPathFromRaw(fp));
                    item.put("size", sz);
                    item.put("mtime", mtime);
                    item.put("isVideo", isMediaVid(low));
                    item.put("isImage", isMediaImg(low));
                    list.add(item);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }

        // Fallback filesystem scan only if MediaStore returned nothing
        if (list.isEmpty()) {
            File root = new File(SD_ROOT);
            ArrayDeque<File> q = new ArrayDeque<File>();
            q.add(root);
            int dirsVisited = 0;
            while (!q.isEmpty() && dirsVisited < 1500) {
                File dir = q.poll();
                dirsVisited++;
                File[] children = dir.listFiles();
                if (children == null) continue;
                for (File f : children) {
                    String fn = f.getName();
                    if (fn.startsWith(".")) continue;
                    String low = fn.toLowerCase(Locale.US);
                    if (f.isDirectory()) {
                        if (low.equals("android")) {
                            File mediaDir = new File(f, "media");
                            if (mediaDir.exists() && mediaDir.isDirectory()) q.add(mediaDir);
                        } else if (!low.equals("cache") && !low.equals("thumbnails")) {
                            q.add(f);
                        }
                    } else {
                        long sz = f.length();
                        if (sz >= minBytes) {
                            JSONObject item = new JSONObject();
                            item.put("name", fn);
                            item.put("path", toSdPath(f));
                            item.put("size", sz);
                            item.put("mtime", f.lastModified());
                            item.put("isVideo", isMediaVid(low));
                            item.put("isImage", isMediaImg(low));
                            list.add(item);
                        }
                    }
                }
            }
            Collections.sort(list, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return Long.compare(b.optLong("size", 0L), a.optLong("size", 0L));
                }
            });
        }

        JSONArray arr = new JSONArray();
        int lim = Math.min(list.size(), 400);
        for (int i = 0; i < lim; i++) arr.put(list.get(i));
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("files", arr);
        sendJson(out, 200, res.toString(), keepAlive);
    }

    private void handleScanCancel(OutputStream out, boolean keepAlive) throws Exception {
        try { ScanDocActivity.cancelFromPc(); } catch (Exception ignored) {}
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(8796);
        } catch (Exception ignored) {}
        sendJson(out, 200, "{\"ok\":true}", keepAlive);
    }

    private void handleScanDoc(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        String scanId = json.optString("scanId", String.valueOf(System.currentTimeMillis()));
        Intent i = new Intent(ctx, ScanDocActivity.class);
        i.putExtra("scanId", scanId);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        boolean startedDirect = false;
        try {
            ctx.startActivity(i);
            startedDirect = true;
        } catch (Exception ignored) {}

        // Also post a high-priority notification so on Android 10-16 BAL restrictions the user can tap immediately
        boolean notified = false;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    NotificationChannel ch = new NotificationChannel(CH_SCAN, "Document Scanner", NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("Open TalqaPhone document scanner");
                    nm.createNotificationChannel(ch);
                }
                PendingIntent pi = PendingIntent.getActivity(ctx, 8796, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? new Notification.Builder(ctx, CH_SCAN)
                        : new Notification.Builder(ctx);
                Notification n = b.setContentTitle("TalqaPhone Scanner")
                        .setContentText("Tap to scan document pages to PC")
                        .setSmallIcon(R.drawable.ic_stat_talqa)
                        .setContentIntent(pi)
                        .setAutoCancel(true)
                        .setPriority(Notification.PRIORITY_HIGH)
                        .build();
                nm.notify(8796, n);
                notified = true;
            }
        } catch (Exception ignored) {}

        sendJson(out, 200, "{\"ok\":true,\"started\":" + startedDirect + ",\"notified\":" + notified + "}", keepAlive);
    }

    private static class AlbumAccum {
        String name;
        String path;
        File realDir;
        int count = 0;
        int videoCount = 0;
        long latestTime = -1L;
        String coverPath = null;
        boolean isVideo = false;
        String videoCoverPath = null;
        long latestVideoTime = -1L;
    }

    private String resolveRealCaseDir(String dirAbs, Map<String, String[]> dirListingCache) {
        if (dirAbs == null || dirAbs.isEmpty()) return dirAbs;
        String rootPrefix = SD_ROOT;
        if (dirAbs.equalsIgnoreCase(SD_ROOT)) return SD_ROOT;
        if (!dirAbs.startsWith(SD_ROOT + "/") && !dirAbs.toLowerCase(Locale.US).startsWith((SD_ROOT + "/").toLowerCase(Locale.US))) {
            return dirAbs;
        }
        String rel = dirAbs.substring(SD_ROOT.length());
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty()) return SD_ROOT;
        String[] parts = rel.split("/");
        File cur = new File(SD_ROOT);
        for (String seg : parts) {
            if (seg == null || seg.isEmpty()) continue;
            String parentPath = cur.getAbsolutePath();
            String[] names = dirListingCache.get(parentPath);
            if (names == null) {
                names = cur.list();
                if (names == null) names = new String[0];
                dirListingCache.put(parentPath, names);
            }
            String matched = seg;
            for (String n : names) {
                if (n != null && n.equalsIgnoreCase(seg)) {
                    matched = n;
                    break;
                }
            }
            cur = new File(cur, matched);
        }
        return cur.getAbsolutePath();
    }

    private void handleAlbums(OutputStream out, boolean keepAlive) throws Exception {
        final Map<String, AlbumAccum> albums = new LinkedHashMap<String, AlbumAccum>();
        final java.util.HashSet<String> seenFiles = new java.util.HashSet<String>();
        final Map<String, String[]> dirListingCache = new HashMap<String, String[]>();

        // Fast MediaStore query (Images + Videos sorted newest first)
        Cursor c = null;
        try {
            String[] proj = {
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                MediaStore.Files.FileColumns.MEDIA_TYPE
            };
            String sel = "(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    + " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")"
                    + " AND " + MediaStore.Files.FileColumns.SIZE + ">0";
            c = ctx.getContentResolver().query(
                    MediaStore.Files.getContentUri("external"),
                    proj, sel, null,
                    MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
            if (c != null) {
                while (c.moveToNext()) {
                    String fp = c.getString(0);
                    if (fp == null) continue;
                    if (!seenFiles.add(fp.toLowerCase(Locale.US))) continue;
                    if (fp.contains("/.")) continue;
                    int slash = fp.lastIndexOf('/');
                    if (slash <= 0) continue;
                    String fn = fp.substring(slash + 1);
                    String fnLow = fn.toLowerCase(Locale.US);
                    if (fnLow.equals("thumb.jpg") || fnLow.startsWith("albumart")) continue;

                    String dirAbs = fp.substring(0, slash);
                    String dirLow = dirAbs.toLowerCase(Locale.US);
                    if (dirLow.contains("/thumbnails") || dirLow.contains("/cache") || dirLow.contains("/stickers") || dirLow.contains("/.trash")) continue;
                    String dirName = dirAbs.substring(dirAbs.lastIndexOf('/') + 1);
                    String dnLow = dirName.toLowerCase(Locale.US);
                    if (dnLow.equals("android") || dnLow.equals("media")) continue;
                    if (dnLow.equals("dcim") && fnLow.equals("thumb.jpg")) continue;

                    int mt = c.getInt(2);
                    boolean isVid = (mt == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO);
                    long mtimeMs = c.getLong(1) * 1000L;

                    String dirSdRaw = toSdPathFromRaw(dirAbs);
                    String dirKey = dirSdRaw.toLowerCase(Locale.US);
                    AlbumAccum acc = albums.get(dirKey);
                    if (acc == null) {
                        acc = new AlbumAccum();
                        String realAbs = resolveRealCaseDir(dirAbs, dirListingCache);
                        String realSd = toSdPathFromRaw(realAbs);
                        acc.realDir = new File(realAbs);
                        acc.path = realSd;
                        acc.name = realSd.equals("/sdcard") ? "Internal Storage" : acc.realDir.getName();
                        albums.put(dirKey, acc);
                    }
                    acc.count++;
                    String sdCover = acc.path + "/" + fn;
                    if (mtimeMs > acc.latestTime || acc.coverPath == null) {
                        if (new File(acc.realDir, fn).exists() || new File(fp).exists()) {
                            acc.latestTime = mtimeMs;
                            acc.coverPath = sdCover;
                            acc.isVideo = isVid;
                        }
                    }
                    if (isVid) {
                        acc.videoCount++;
                        if (mtimeMs > acc.latestVideoTime || acc.videoCoverPath == null) {
                            if (new File(acc.realDir, fn).exists() || new File(fp).exists()) {
                                acc.latestVideoTime = mtimeMs;
                                acc.videoCoverPath = sdCover;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }

        ArrayList<JSONObject> list = new ArrayList<JSONObject>();
        for (AlbumAccum acc : albums.values()) {
            if (acc.realDir == null || !acc.realDir.exists() || !acc.realDir.isDirectory()) continue;
            String[] names = acc.realDir.list();
            if (names != null) {
                int diskMediaCount = 0;
                int diskVideoCount = 0;
                for (String fn : names) {
                    if (fn == null || fn.startsWith(".")) continue;
                    String fnLow = fn.toLowerCase(Locale.US);
                    if (fnLow.equals("thumb.jpg") || fnLow.startsWith("albumart")) continue;
                    boolean img = isMediaImg(fnLow);
                    boolean vid = !img && isMediaVid(fnLow);
                    if (img || vid) {
                        diskMediaCount++;
                        if (vid) diskVideoCount++;
                    }
                }
                acc.count = diskMediaCount;
                acc.videoCount = diskVideoCount;
            }
            if (acc.count <= 0) continue;
            if (acc.coverPath == null) {
                File[] children = acc.realDir.listFiles();
                if (children != null) {
                    long bestTime = -1L;
                    for (File cf : children) {
                        if (!cf.isFile()) continue;
                        String fn = cf.getName();
                        if (fn.startsWith(".")) continue;
                        String fnLow = fn.toLowerCase(Locale.US);
                        if (fnLow.equals("thumb.jpg") || fnLow.startsWith("albumart")) continue;
                        boolean img = isMediaImg(fnLow);
                        boolean vid = !img && isMediaVid(fnLow);
                        if ((img || vid) && cf.lastModified() > bestTime) {
                            bestTime = cf.lastModified();
                            acc.coverPath = acc.path + "/" + fn;
                            acc.latestTime = bestTime;
                            acc.isVideo = vid;
                        }
                    }
                }
            }
            if (acc.coverPath == null) continue;
            JSONObject alb = new JSONObject();
            alb.put("name", acc.name);
            alb.put("path", acc.path);
            alb.put("count", acc.count);
            alb.put("videoCount", acc.videoCount);
            alb.put("coverPath", acc.coverPath);
            alb.put("isVideo", acc.isVideo);
            alb.put("latestTime", acc.latestTime);
            if (acc.videoCoverPath != null) {
                alb.put("videoCoverPath", acc.videoCoverPath);
                alb.put("latestVideoTime", acc.latestVideoTime);
            }
            list.add(alb);
        }

        // Fallback filesystem scan only if MediaStore returned empty
        if (list.isEmpty()) {
            File root = new File(SD_ROOT);
            ArrayDeque<File> q = new ArrayDeque<File>();
            ArrayDeque<Integer> depths = new ArrayDeque<Integer>();
            q.add(root);
            depths.add(0);
            int dirsVisited = 0;

            while (!q.isEmpty() && dirsVisited < 1200) {
                File dir = q.poll();
                int depth = depths.poll();
                dirsVisited++;
                File[] children = dir.listFiles();
                if (children == null) continue;

                int mediaCount = 0;
                int videoCount = 0;
                File newestFile = null;
                long newestTime = -1;
                boolean newestIsVid = false;
                File newestVidFile = null;
                long newestVidTime = -1;

                for (File f : children) {
                    String fn = f.getName();
                    if (fn.startsWith(".")) continue;
                    String low = fn.toLowerCase(Locale.US);
                    if (f.isDirectory()) {
                        if (depth < 5 && !low.equals("android") && !low.equals("cache") && !low.equals("thumbnails") && !low.equals("stickers")) {
                            q.add(f);
                            depths.add(depth + 1);
                        } else if (depth == 0 && low.equals("android")) {
                            File mediaDir = new File(f, "media");
                            if (mediaDir.exists() && mediaDir.isDirectory()) {
                                q.add(mediaDir);
                                depths.add(1);
                            }
                        }
                    } else if (!low.equals("thumb.jpg") && !low.startsWith("albumart")) {
                        String dirLow = dir.getName().toLowerCase(Locale.US);
                        if (dirLow.equals("dcim") || dirLow.equals("android") || dirLow.equals("media") || dirLow.equals("0")) continue;
                        boolean img = isMediaImg(low);
                        boolean vid = !img && isMediaVid(low);
                        if (img || vid) {
                            mediaCount++;
                            long lm = f.lastModified();
                            if (lm > newestTime) {
                                newestTime = lm;
                                newestFile = f;
                                newestIsVid = vid;
                            }
                            if (vid) {
                                videoCount++;
                                if (lm > newestVidTime) {
                                    newestVidTime = lm;
                                    newestVidFile = f;
                                }
                            }
                        }
                    }
                }

                if (mediaCount > 0 && newestFile != null) {
                    String dirSd = toSdPath(dir);
                    String name = dir.getName();
                    if (dirSd.equals("/sdcard")) name = "Internal Storage";
                    JSONObject alb = new JSONObject();
                    alb.put("name", name);
                    alb.put("path", dirSd);
                    alb.put("count", mediaCount);
                    alb.put("videoCount", videoCount);
                    alb.put("coverPath", toSdPath(newestFile));
                    alb.put("isVideo", newestIsVid);
                    alb.put("latestTime", newestTime);
                    if (newestVidFile != null) {
                        alb.put("videoCoverPath", toSdPath(newestVidFile));
                        alb.put("latestVideoTime", newestVidTime);
                    }
                    list.add(alb);
                }
            }
        }

        Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                return Long.compare(b.optLong("latestTime", 0L), a.optLong("latestTime", 0L));
            }
        });

        JSONArray arr = new JSONArray();
        for (JSONObject alb : list) arr.put(alb);
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("albums", arr);
        sendJson(out, 200, res.toString(), keepAlive);
    }

    private void handleSearch(String qParam, OutputStream out, boolean keepAlive) throws Exception {
        String q = (qParam == null) ? "" : qParam.trim();
        String qLow = q.toLowerCase(Locale.ROOT);
        JSONArray arr = new JSONArray();
        if (qLow.length() >= 1) {
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            // 1. Check top-level directories under SD_ROOT so folders match immediately
            File rootDir = new File(SD_ROOT);
            File[] topDirs = rootDir.listFiles();
            if (topDirs != null) {
                for (File d : topDirs) {
                    if (!d.isDirectory()) continue;
                    String dn = d.getName();
                    if (dn.startsWith(".")) continue;
                    if (dn.toLowerCase(Locale.ROOT).contains(qLow)) {
                        String sdP = toSdPath(d);
                        seen.add(sdP);
                        JSONObject item = new JSONObject();
                        item.put("name", dn);
                        item.put("path", sdP);
                        item.put("dir", "/sdcard");
                        item.put("isDir", true);
                        item.put("kind", "dir");
                        item.put("ext", "");
                        item.put("size", 0);
                        item.put("mtime", d.lastModified());
                        arr.put(item);
                    }
                }
            }

            // 2. Fast MediaStore LIKE query
            Cursor c = null;
            try {
                String escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                String[] proj = {
                    MediaStore.Files.FileColumns.DATA,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATE_MODIFIED
                };
                String sel = MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ? ESCAPE '\\'";
                String[] args = { "%" + escaped + "%" };
                if (Build.VERSION.SDK_INT >= 30) {
                    Bundle qArgs = new Bundle();
                    qArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel);
                    qArgs.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args);
                    qArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
                    qArgs.putInt(ContentResolver.QUERY_ARG_LIMIT, 180);
                    c = ctx.getContentResolver().query(MediaStore.Files.getContentUri("external"), proj, qArgs, null);
                } else {
                    c = ctx.getContentResolver().query(
                            MediaStore.Files.getContentUri("external"),
                            proj, sel, args,
                            MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC LIMIT 180");
                }
                if (c != null) {
                    while (c.moveToNext() && arr.length() < 150) {
                        String fp = c.getString(0);
                        if (fp == null || fp.contains("/.")) continue;
                        File f = new File(fp);
                        if (!f.exists()) continue;
                        String name = c.getString(1);
                        if (name == null || name.isEmpty()) name = f.getName();
                        if (name.startsWith(".")) continue;
                        String rel = toSdPathFromRaw(fp);
                        if (!seen.add(rel)) continue;
                        boolean isDir = f.isDirectory();
                        int slash = rel.lastIndexOf('/');
                        String parentDir = slash > 0 ? rel.substring(0, slash) : "/sdcard";
                        String kind = classifyKind(name, isDir);
                        int dot = name.lastIndexOf('.');
                        String ext = (!isDir && dot >= 0) ? name.substring(dot).toLowerCase(Locale.ROOT) : "";
                        long mtime = c.getLong(3) * 1000L;
                        if (mtime <= 0) mtime = f.lastModified();
                        JSONObject item = new JSONObject();
                        item.put("name", name);
                        item.put("path", rel);
                        item.put("dir", parentDir);
                        item.put("isDir", isDir);
                        item.put("kind", kind);
                        item.put("ext", ext);
                        item.put("size", isDir ? 0 : c.getLong(2));
                        item.put("mtime", mtime);
                        arr.put(item);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (c != null) try { c.close(); } catch (Exception ignored) {}
            }
        }
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("items", arr);
        sendJson(out, 200, res.toString(), keepAlive);
    }

    private void handleMediaVersion(OutputStream out, boolean keepAlive) throws Exception {
        long count = 0;
        long maxMod = 0;
        long topId = 0;
        Cursor c = null;
        try {
            String[] proj = {
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            };
            String sel = MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                + " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
            if (Build.VERSION.SDK_INT >= 26) {
                Bundle qArgs = new Bundle();
                qArgs.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel);
                qArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
                c = ctx.getContentResolver().query(MediaStore.Files.getContentUri("external"), proj, qArgs, null);
            } else {
                c = ctx.getContentResolver().query(
                        MediaStore.Files.getContentUri("external"),
                        proj, sel, null,
                        MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
            }
            if (c != null) {
                count = c.getCount();
                if (c.moveToFirst()) {
                    topId = c.getLong(0);
                    maxMod = c.getLong(1);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "media-version err: " + e.getMessage());
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        sendJson(out, 200, "{\"ok\":true,\"sig\":\"" + count + ":" + maxMod + ":" + topId + "\"}", keepAlive);
    }

    private void handleAllMedia(String type, OutputStream out, boolean keepAlive) throws Exception {
        boolean videosOnly = "video".equals(type);
        JSONArray arr = new JSONArray();
        String[] proj = {
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Video.VideoColumns.DURATION
        };
        String sel = (videosOnly
            ? (MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
            : ("(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                + " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")"))
            + " AND " + MediaStore.Files.FileColumns.SIZE + ">0";
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                proj, sel, null,
                MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC"
            );
            if (c != null) {
                int iData = c.getColumnIndex(MediaStore.Files.FileColumns.DATA);
                int iName = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME);
                int iSize = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE);
                int iMod  = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED);
                int iType = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE);
                int iDur  = c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION);
                while (c.moveToNext() && arr.length() < 25000) {
                    String fp = iData >= 0 ? c.getString(iData) : null;
                    if (fp == null || fp.contains("/.")) continue;
                    String fpLow = fp.toLowerCase(Locale.US);
                    if (fpLow.contains("/thumbnails") || fpLow.contains("/cache") || fpLow.contains("/stickers") || fpLow.contains("/.trash")) continue;
                    String sdPath = toSdPathFromRaw(fp);
                    String name = (iName >= 0 && c.getString(iName) != null) ? c.getString(iName) : new File(fp).getName();
                    String nLow = name.toLowerCase(Locale.US);
                    if (nLow.equals("thumb.jpg") || nLow.startsWith("albumart")) continue;
                    int mt = iType >= 0 ? c.getInt(iType) : 0;
                    boolean isVid = (mt == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO);
                    long sz = iSize >= 0 ? c.getLong(iSize) : 0L;
                    long mtime = (iMod >= 0 ? c.getLong(iMod) : 0L) * 1000L;
                    JSONObject it = new JSONObject();
                    it.put("name", name);
                    it.put("path", sdPath);
                    it.put("isDir", false);
                    it.put("size", sz);
                    it.put("mtime", mtime);
                    it.put("kind", isVid ? "video" : "image");
                    if (isVid && iDur >= 0) {
                        int durSec = (int) (c.getLong(iDur) / 1000L);
                        if (durSec > 0) it.put("duration", durSec);
                    }
                    arr.put(it);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("dir", videosOnly ? "__all_videos__" : "__all_media__");
        resp.put("items", arr);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private void handleList(String dirParam, OutputStream out, boolean keepAlive) throws Exception {
        String safeDir = (dirParam == null || dirParam.isEmpty()) ? "/sdcard/DCIM/Camera" : dirParam;
        File dir = resolveSdFile(safeDir);
        if (dir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid path\"}", keepAlive);
            return;
        }
        File[] files = dir.listFiles();
        JSONArray arr = new JSONArray();
        Map<String, Integer> vidDurs = null;

        if (files != null) {
            int dirStatsComputed = 0;
            for (File f : files) {
                String name = f.getName();
                if (name.startsWith(".")) continue;
                boolean isDir = f.isDirectory();
                String kind = classifyKind(name, isDir);
                JSONObject it = new JSONObject();
                it.put("name", name);
                it.put("path", toSdPath(f));
                it.put("isDir", isDir);
                it.put("size", isDir ? 0 : f.length());
                it.put("mtime", f.lastModified());
                it.put("kind", kind);
                if (isDir && dirStatsComputed < 200) {
                    dirStatsComputed++;
                    try {
                        File[] children = f.listFiles();
                        if (children != null) {
                            int cTotal = 0, cDirs = 0, cFiles = 0, cPhotos = 0, cVideos = 0, cAudio = 0;
                            for (File ch : children) {
                                String cn = ch.getName();
                                if (cn == null || cn.startsWith(".")) continue;
                                cTotal++;
                                if (ch.isDirectory()) {
                                    cDirs++;
                                } else {
                                    cFiles++;
                                    String ck = classifyKind(cn, false);
                                    if ("image".equals(ck)) cPhotos++;
                                    else if ("video".equals(ck)) cVideos++;
                                    else if ("audio".equals(ck)) cAudio++;
                                }
                            }
                            JSONObject ds = new JSONObject();
                            ds.put("total", cTotal);
                            ds.put("dirs", cDirs);
                            ds.put("files", cFiles);
                            ds.put("photos", cPhotos);
                            ds.put("videos", cVideos);
                            ds.put("audio", cAudio);
                            it.put("dirStats", ds);
                        }
                    } catch (Exception ignored) {}
                } else if ("video".equals(kind)) {
                    if (vidDurs == null) vidDurs = queryVideoDurationsForDir(dir);
                    Integer d = vidDurs.get(name);
                    if (d != null && d > 0) it.put("duration", d);
                }
                arr.put(it);
            }
        }
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("dir", toSdPath(dir));
        resp.put("items", arr);
        sendJson(out, 200, resp.toString(), keepAlive);
    }

    private String hashThumbKey(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(raw.hashCode());
        }
    }

    private byte[] readDiskThumb(String keyHash) {
        File f = new File(diskThumbDir, keyHash + ".jpg");
        if (!f.exists() || !f.isFile() || f.length() <= 0 || f.length() > 512 * 1024) return null;
        FileInputStream fis = null;
        try {
            byte[] buf = new byte[(int) f.length()];
            fis = new FileInputStream(f);
            int off = 0;
            while (off < buf.length) {
                int rd = fis.read(buf, off, buf.length - off);
                if (rd <= 0) break;
                off += rd;
            }
            if (off == buf.length) {
                f.setLastModified(System.currentTimeMillis());
                return buf;
            }
        } catch (Exception ignored) {
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) {}
        }
        return null;
    }

    private void writeDiskThumb(String keyHash, byte[] jpg) {
        if (jpg == null || jpg.length == 0) return;
        File tmp = new File(diskThumbDir, keyHash + "_" + Thread.currentThread().getId() + ".tmp");
        File dst = new File(diskThumbDir, keyHash + ".jpg");
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp);
            fos.write(jpg);
            fos.flush();
            fos.close();
            fos = null;
            tmp.renameTo(dst);
            maybePruneDiskThumbs();
        } catch (Exception ignored) {
            if (tmp.exists()) tmp.delete();
        } finally {
            if (fos != null) try { fos.close(); } catch (Exception ignored) {}
        }
    }

    private void maybePruneDiskThumbs() {
        long now = System.currentTimeMillis();
        if (now - lastDiskPruneTs < 120000L) return;
        synchronized (diskCacheLock) {
            if (now - lastDiskPruneTs < 120000L) return;
            lastDiskPruneTs = now;
            File[] files = diskThumbDir.listFiles();
            if (files == null || files.length < 200) return;
            long total = 0L;
            for (File f : files) total += f.length();
            if (total <= DISK_THUMB_MAX_BYTES && files.length <= DISK_THUMB_MAX_FILES) return;
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            int count = files.length;
            for (File f : files) {
                if (total <= (DISK_THUMB_MAX_BYTES * 3 / 4) && count <= (DISK_THUMB_MAX_FILES * 3 / 4)) break;
                long sz = f.length();
                if (f.delete()) {
                    total -= sz;
                    count--;
                }
            }
        }
    }

    private void handleThumb(String pathParam, boolean isVideo, OutputStream out, boolean keepAlive) throws Exception {
        if (pathParam == null) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return; }
        File f = resolveSdFile(pathParam);
        if (f == null || !f.exists() || !f.isFile()) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return; }

        String rawKey = (isVideo ? "v|" : "i|") + f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
        byte[] cached = thumbCache.get(rawKey);
        if (cached != null) {
            sendThumb(out, cached, keepAlive);
            return;
        }
        String keyHash = hashThumbKey(rawKey);
        byte[] diskCached = readDiskThumb(keyHash);
        if (diskCached != null) {
            thumbCache.put(rawKey, diskCached);
            sendThumb(out, diskCached, keepAlive);
            return;
        }

        Bitmap bmp = null;
        boolean responseSent = false;
        try {
            if (isVideo) {
                bmp = extractVideoThumb(f, 320);
                if (bmp != null) bmp = transformBitmap(bmp, 0, 320);
            } else {
                String low = f.getName().toLowerCase(Locale.US);
                int deg = 0;
                byte[] exifThumb = null;
                if (low.endsWith(".jpg") || low.endsWith(".jpeg")) {
                    try {
                        ExifInterface exif = new ExifInterface(f.getAbsolutePath());
                        deg = exifDegrees(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
                        if (exif.hasThumbnail()) {
                            exifThumb = exif.getThumbnail();
                        }
                    } catch (Exception ignored) {}
                }
                if (exifThumb != null && exifThumb.length > 512) {
                    BitmapFactory.Options eOpts = new BitmapFactory.Options();
                    eOpts.inPreferredConfig = Bitmap.Config.RGB_565;
                    bmp = BitmapFactory.decodeByteArray(exifThumb, 0, exifThumb.length, eOpts);
                    if (bmp != null && Math.max(bmp.getWidth(), bmp.getHeight()) < 96) {
                        bmp.recycle();
                        bmp = null;
                    }
                }
                if (bmp == null) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
                    int maxDim = Math.max(opts.outWidth, opts.outHeight);
                    int sample = 1;
                    while (maxDim / (sample * 2) >= 260) sample *= 2;
                    BitmapFactory.Options dec = new BitmapFactory.Options();
                    dec.inSampleSize = sample;
                    dec.inPreferredConfig = Bitmap.Config.RGB_565;
                    bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), dec);
                    if (bmp != null && deg == 0 && !low.endsWith(".jpg") && !low.endsWith(".jpeg")) {
                        try {
                            ExifInterface exif = new ExifInterface(f.getAbsolutePath());
                            deg = exifDegrees(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
                        } catch (Exception ignored) {}
                    }
                }
                if (bmp != null) {
                    bmp = transformBitmap(bmp, deg, 280);
                }
            }
        } catch (Exception ignored) {}

        if (bmp == null) {
            sendSimple(out, 404, "text/plain", new byte[0], keepAlive);
            return;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos);
        bmp.recycle();
        byte[] jpg = baos.toByteArray();
        thumbCache.put(rawKey, jpg);
        writeDiskThumb(keyHash, jpg);
        sendThumb(out, jpg, keepAlive);
    }

    private void handleView(String pathParam, String maxParam, OutputStream out, boolean keepAlive) throws Exception {
        if (pathParam == null) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return; }
        File f = resolveSdFile(pathParam);
        if (f == null || !f.exists() || !f.isFile()) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return; }

        int maxDim = 1600;
        if (maxParam != null && !maxParam.isEmpty()) {
            try { maxDim = Math.max(720, Math.min(2560, Integer.parseInt(maxParam.trim()))); } catch (Exception ignored) {}
        }

        String low = f.getName().toLowerCase(Locale.US);
        if (f.length() <= 450L * 1024L || low.endsWith(".gif") || low.endsWith(".svg")) {
            handleFile(pathParam, null, false, out, keepAlive);
            return;
        }

        String rawKey = "view|" + f.getAbsolutePath() + "|" + f.lastModified() + "|" + maxDim;
        byte[] cached = viewCache.get(rawKey);
        if (cached != null) {
            sendThumb(out, cached, keepAlive);
            return;
        }
        String diskKey = "v_" + hashThumbKey(rawKey);
        byte[] diskCached = readDiskThumb(diskKey);
        if (diskCached != null) {
            viewCache.put(rawKey, diskCached);
            sendThumb(out, diskCached, keepAlive);
            return;
        }

        Bitmap bmp = null;
        boolean responseSent = false;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int w = o.outWidth, h = o.outHeight;
            if (w <= 0 || h <= 0) {
                handleFile(pathParam, null, false, out, keepAlive);
                return;
            }
            int sample = 1;
            while ((w / (sample * 2)) >= maxDim || (h / (sample * 2)) >= maxDim) sample *= 2;

            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
            if (bmp == null) {
                handleFile(pathParam, null, false, out, keepAlive);
                return;
            }

            int deg = 0;
            try {
                ExifInterface exif = new ExifInterface(f.getAbsolutePath());
                deg = exifDegrees(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
            } catch (Exception ignored) {}

            int bw = bmp.getWidth(), bh = bmp.getHeight();
            if (deg != 0 || Math.max(bw, bh) > (int) (maxDim * 1.15f)) {
                bmp = transformBitmap(bmp, deg, maxDim);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos);
            bmp.recycle();
            bmp = null;
            byte[] jpg = baos.toByteArray();
            viewCache.put(rawKey, jpg);
            writeDiskThumb(diskKey, jpg);
            responseSent = true;
            sendThumb(out, jpg, keepAlive);
        } catch (Throwable t) {
            if (bmp != null && !bmp.isRecycled()) { try { bmp.recycle(); } catch (Exception ignored) {} }
            if (!responseSent) handleFile(pathParam, null, false, out, keepAlive);
        }
    }

    private Bitmap extractVideoThumb(File f, int targetMax) {
        boolean acquired = false;
        try {
            VIDEO_THUMB_SEM.acquire();
            acquired = true;
            MediaMetadataRetriever mmr = new MediaMetadataRetriever();
            FileInputStream fis = null;
            try {
                fis = new FileInputStream(f);
                mmr.setDataSource(fis.getFD());
                Bitmap b = null;
                if (Build.VERSION.SDK_INT >= 27) {
                    try {
                        b = mmr.getScaledFrameAtTime(500000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetMax, targetMax);
                        if (b == null) b = mmr.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetMax, targetMax);
                    } catch (Exception ignored) {}
                }
                if (b == null) b = mmr.getFrameAtTime(500000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (b == null) b = mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (b == null) b = mmr.getFrameAtTime(-1L);
                if (b != null) return b;
            } catch (Exception ignored) {
            } finally {
                try { mmr.release(); } catch (Exception ignored) {}
                if (fis != null) try { fis.close(); } catch (Exception ignored) {}
            }
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    return ThumbnailUtils.createVideoThumbnail(f, new android.util.Size(targetMax, targetMax), null);
                } catch (Exception ignored) {}
            }
            try {
                return ThumbnailUtils.createVideoThumbnail(f.getAbsolutePath(), MediaStore.Images.Thumbnails.MINI_KIND);
            } catch (Exception ignored) {}
        } catch (Exception ignored) {
        } finally {
            if (acquired) VIDEO_THUMB_SEM.release();
        }
        return null;
    }

    private static int exifDegrees(int ori) {
        if (ori == ExifInterface.ORIENTATION_ROTATE_90) return 90;
        if (ori == ExifInterface.ORIENTATION_ROTATE_180) return 180;
        if (ori == ExifInterface.ORIENTATION_ROTATE_270) return 270;
        return 0;
    }

    private Bitmap transformBitmap(Bitmap src, int deg, int maxDim) {
        int w = src.getWidth(), h = src.getHeight();
        boolean needScale = (w > maxDim || h > maxDim);
        if (!needScale && deg == 0) return src;
        Matrix m = new Matrix();
        if (needScale) {
            float ratio = (float) maxDim / Math.max(w, h);
            m.postScale(ratio, ratio);
        }
        if (deg != 0) m.postRotate(deg);
        Bitmap out = Bitmap.createBitmap(src, 0, 0, w, h, m, true);
        if (out != src) src.recycle();
        return out;
    }

    private boolean handleFile(String pathParam, String rangeHdr, boolean headOnly, OutputStream out, boolean keepAlive) throws Exception {
        return handleFile(pathParam, rangeHdr, headOnly, false, out, keepAlive);
    }

    private boolean handleFile(String pathParam, String rangeHdr, boolean headOnly, boolean fastCloud, OutputStream out, boolean keepAlive) throws Exception {
        if (pathParam == null) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return keepAlive; }
        File f = resolveSdFile(pathParam);
        if (f == null || !f.exists() || !f.isFile()) { sendSimple(out, 404, "text/plain", new byte[0], keepAlive); return keepAlive; }
        if (fastCloud) {
            f = resolveFastCloudCachedFile(f);
        }
        long total = f.length();
        String mime = guessMime(f.getName());

        long start = 0, end = total - 1;
        boolean partial = false;
        if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
            String spec = rangeHdr.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String leftStr = spec.substring(0, dash).trim();
                    String rightStr = spec.substring(dash + 1).trim();
                    if (leftStr.isEmpty() && !rightStr.isEmpty()) {
                        // Suffix range: bytes=-500
                        long suffix = Long.parseLong(rightStr);
                        if (suffix <= 0 || total == 0) {
                            sendRangeNotSatisfiable(out, total, keepAlive);
                            return keepAlive;
                        }
                        start = Math.max(0L, total - suffix);
                        end = total - 1;
                        partial = true;
                    } else if (!leftStr.isEmpty()) {
                        start = Long.parseLong(leftStr);
                        end = rightStr.isEmpty() ? (total - 1) : Long.parseLong(rightStr);
                        if (total == 0 || start < 0 || start >= total || end < start) {
                            sendRangeNotSatisfiable(out, total, keepAlive);
                            return keepAlive;
                        }
                        if (end >= total) end = total - 1;
                        partial = true;
                    }
                } catch (Exception e) {
                    sendRangeNotSatisfiable(out, total, keepAlive);
                    return keepAlive;
                }
            }
        }

        long len = total == 0 ? 0 : (end - start) + 1;
        StringBuilder sb = new StringBuilder();
        if (partial) {
            sb.append("HTTP/1.1 206 Partial Content\r\n");
            sb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
        } else {
            sb.append("HTTP/1.1 200 OK\r\n");
        }
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Content-Length: ").append(len).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        if (keepAlive) sb.append("Keep-Alive: timeout=25, max=200\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        if (!headOnly && len > 0) {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            long sent = 0;
            try {
                raf.seek(start);
                byte[] buf = new byte[262144];
                long left = len;
                while (left > 0) {
                    int rd = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (rd <= 0) break;
                    out.write(buf, 0, rd);
                    left -= rd;
                    sent += rd;
                }
                out.flush();
            } finally {
                raf.close();
            }
            if (sent < len) return false;
        }
        return keepAlive;
    }

    private File resolveFastCloudCachedFile(File orig) {
        try {
            String low = orig.getName().toLowerCase(Locale.US);
            long sz = orig.length();
            boolean isPhoto = (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")) && sz > 450L * 1024L;
            boolean isMp4 = low.endsWith(".mp4") && sz > 3L * 1024L * 1024L;
            if (!isPhoto && !isMp4) return orig;
            long now = System.currentTimeMillis();
            File[] stale = ctx.getCacheDir().listFiles();
            if (stale != null) {
                for (File sf : stale) {
                    if (sf != null && sf.getName().startsWith("cloud_pull_") && (now - sf.lastModified()) >= 900_000L) {
                        try { sf.delete(); } catch (Exception ignored) {}
                    }
                }
            }
            String ext = isMp4 ? ".mp4" : ".jpg";
            File cacheFile = new File(ctx.getCacheDir(), "cloud_pull_" + hashThumbKey(orig.getAbsolutePath() + "|" + orig.lastModified()) + ext);
            if (cacheFile.exists() && cacheFile.length() > 8192L && (System.currentTimeMillis() - cacheFile.lastModified()) < 900_000L) {
                return cacheFile;
            }
            synchronized (("cloud_opt_" + cacheFile.getName()).intern()) {
                if (cacheFile.exists() && cacheFile.length() > 8192L && (System.currentTimeMillis() - cacheFile.lastModified()) < 900_000L) {
                    return cacheFile;
                }
                File opt = SmartMediaCompressor.prepareFastCloudCopy(ctx, orig);
                if (opt != null && opt != orig && opt.exists() && opt.length() > 8192L) {
                    if (cacheFile.exists()) cacheFile.delete();
                    if (!opt.renameTo(cacheFile)) {
                        return opt;
                    }
                    return cacheFile;
                }
            }
        } catch (Throwable ignored) {}
        return orig;
    }

    private void sendRangeNotSatisfiable(OutputStream out, long total, boolean keepAlive) throws IOException {
        String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + total +
                "\r\nContent-Length: 0\r\nConnection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private boolean handleUpload(String dirParam, String nameParam, BufferedInputStream in, long len, boolean chunked, OutputStream out, boolean keepAlive) throws Exception {
        File dir = resolveSdFile(dirParam);
        if (dir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid directory\"}", false);
            return false;
        }
        if (!dir.exists()) dir.mkdirs();
        String baseName = (nameParam == null || nameParam.isEmpty()) ? ("file_" + System.currentTimeMillis()) : new File(nameParam).getName();
        if (!isValidEntryName(baseName)) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid file name\"}", false);
            return false;
        }
        File dst = new File(dir, baseName);
        File tmp = new File(dir, "." + baseName + ".talqa_tmp_" + System.nanoTime());
        boolean complete = false;
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[262144];
            if (chunked) {
                while (true) {
                    String szLine = readLine(in);
                    if (szLine == null) break;
                    int semi = szLine.indexOf(';');
                    if (semi >= 0) szLine = szLine.substring(0, semi);
                    szLine = szLine.trim();
                    if (szLine.isEmpty()) continue;
                    long chunkSz = Long.parseLong(szLine, 16);
                    if (chunkSz < 0) break;
                    if (chunkSz == 0) {
                        // Drain optional trailer headers until blank line
                        String tr;
                        while ((tr = readLine(in)) != null && !tr.isEmpty()) {}
                        complete = true;
                        break;
                    }
                    long rem = chunkSz;
                    while (rem > 0) {
                        int rd = in.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (rd <= 0) break;
                        fos.write(buf, 0, rd);
                        rem -= rd;
                    }
                    if (rem > 0) break;
                    // Consume trailing CRLF after chunk
                    readLine(in);
                }
            } else if (len >= 0) {
                long left = len;
                while (left > 0) {
                    int rd = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (rd <= 0) break;
                    fos.write(buf, 0, rd);
                    left -= rd;
                }
                complete = (left == 0);
            }
            fos.flush();
        } finally {
            try { fos.close(); } catch (Exception ignored) {}
        }

        if (!complete) {
            tmp.delete();
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Incomplete upload\"}", false);
            return false;
        }
        if (dst.exists()) dst.delete();
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            sendJson(out, 500, "{\"ok\":false,\"error\":\"Failed to finalize upload\"}", keepAlive);
            return keepAlive;
        }
        scanFile(dst);
        sendJson(out, 200, "{\"ok\":true}", keepAlive);
        return keepAlive;
    }

    private boolean handleUploadChunk(Map<String, String> query, BufferedInputStream in, long contentLen, OutputStream out, boolean keepAlive) throws Exception {
        String id = query.get("id");
        if (id == null || !id.matches("[a-zA-Z0-9_-]{4,64}")) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid id\"}", false);
            return false;
        }
        File dir = resolveSdFile(query.get("dir"));
        if (dir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid directory\"}", false);
            return false;
        }
        long offset = 0;
        try {
            String offStr = query.get("offset");
            if (offStr != null && !offStr.isEmpty()) offset = Long.parseLong(offStr);
        } catch (Exception e) {
            offset = -1;
        }
        if (offset < 0 || offset > 20L * 1024L * 1024L * 1024L || contentLen < 0 || contentLen > 8L * 1024L * 1024L) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid offset or length\"}", false);
            return false;
        }
        if (!dir.exists()) dir.mkdirs();
        File part = new File(dir, ".talqa_up_" + id + ".part");
        synchronized (("tq_up_init_" + id).intern()) {
            if (!part.exists()) {
                new FileOutputStream(part).close();
                long now = System.currentTimeMillis();
                File[] oldParts = dir.listFiles();
                if (oldParts != null) {
                    for (File op : oldParts) {
                        if (op != null && op.getName().startsWith(".talqa_up_") && op.getName().endsWith(".part")
                                && !op.getName().equals(part.getName()) && (now - op.lastModified()) > 3600_000L) {
                            try { op.delete(); } catch (Exception ignored) {}
                        }
                    }
                }
            }
        }
        long curOffset = offset;
        long left = contentLen;
        RandomAccessFile raf = new RandomAccessFile(part, "rw");
        try {
            FileChannel ch = raf.getChannel();
            byte[] buf = new byte[65536];
            while (left > 0) {
                int rd = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (rd <= 0) break;
                ByteBuffer bb = ByteBuffer.wrap(buf, 0, rd);
                while (bb.hasRemaining()) {
                    curOffset += ch.write(bb, curOffset);
                }
                left -= rd;
            }
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }
        if (left > 0) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Incomplete chunk\"}", false);
            return false;
        }
        sendJson(out, 200, "{\"ok\":true,\"offset\":" + offset + ",\"written\":" + contentLen + "}", keepAlive);
        return keepAlive;
    }

    private boolean handleUploadCommit(Map<String, String> query, OutputStream out, boolean keepAlive) throws Exception {
        String id = query.get("id");
        if (id == null || !id.matches("[a-zA-Z0-9_-]{4,64}")) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid id\"}", keepAlive);
            return keepAlive;
        }
        File dir = resolveSdFile(query.get("dir"));
        if (dir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid directory\"}", keepAlive);
            return keepAlive;
        }
        String nameParam = query.get("name");
        String baseName = (nameParam == null || nameParam.isEmpty()) ? ("file_" + System.currentTimeMillis()) : new File(nameParam).getName();
        if (!isValidEntryName(baseName)) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid file name\"}", keepAlive);
            return keepAlive;
        }
        long total = 0;
        try {
            String tStr = query.get("total");
            if (tStr != null && !tStr.isEmpty()) total = Long.parseLong(tStr);
        } catch (Exception ignored) {}
        File part = new File(dir, ".talqa_up_" + id + ".part");
        if (!part.exists() || (total > 0 && part.length() != total)) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Incomplete upload\"}", keepAlive);
            return keepAlive;
        }
        File dst = new File(dir, baseName);
        if (!part.renameTo(dst)) {
            if (dst.exists()) dst.delete();
            if (!part.renameTo(dst)) {
                sendJson(out, 500, "{\"ok\":false,\"error\":\"Failed to finalize upload\"}", keepAlive);
                return keepAlive;
            }
        }
        scanFile(dst);
        sendJson(out, 200, "{\"ok\":true,\"size\":" + dst.length() + "}", keepAlive);
        return keepAlive;
    }

    private boolean handleUploadAbort(Map<String, String> query, OutputStream out, boolean keepAlive) throws Exception {
        String id = query.get("id");
        if (id != null && id.matches("[a-zA-Z0-9_-]{4,64}")) {
            File dir = resolveSdFile(query.get("dir"));
            if (dir != null) {
                File part = new File(dir, ".talqa_up_" + id + ".part");
                if (part.exists()) try { part.delete(); } catch (Exception ignored) {}
            }
        }
        sendJson(out, 200, "{\"ok\":true}", keepAlive);
        return keepAlive;
    }

    private void handleDelete(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONArray arr = json.optJSONArray("paths");
        int count = 0;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                File f = resolveSdFile(arr.optString(i));
                if (f == null || isSdRoot(f)) {
                    sendJson(out, 403, "{\"ok\":false,\"error\":\"Forbidden path\"}", keepAlive);
                    return;
                }
                if (deleteRec(f)) {
                    count++;
                    scanFile(f);
                }
            }
        }
        sendJson(out, 200, "{\"ok\":true,\"deleted\":" + count + "}", keepAlive);
    }

    private boolean deleteRec(File f) {
        if (f == null || isSdRoot(f) || !f.exists()) return false;
        try {
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                return f.delete();
            }
        } catch (Exception ignored) {}
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRec(c);
        }
        return f.delete();
    }

    private void handleRename(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        File oldF = resolveSdFile(json.optString("oldPath"));
        String newName = json.optString("newName").trim();
        if (oldF == null || isSdRoot(oldF) || !oldF.exists() || !isValidEntryName(newName)) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid name or path\"}", keepAlive);
            return;
        }
        File newF = new File(oldF.getParentFile(), newName);
        if (newF.exists()) {
            sendJson(out, 409, "{\"ok\":false,\"error\":\"Target already exists\"}", keepAlive);
            return;
        }
        boolean ok = oldF.renameTo(newF);
        if (ok) { scanFile(oldF); scanFile(newF); }
        sendJson(out, 200, "{\"ok\":" + ok + ",\"newName\":" + JSONObject.quote(newName) + "}", keepAlive);
    }

    private void handleMkdir(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        File dir = resolveSdFile(json.optString("dir"));
        String name = json.optString("name").trim();
        if (dir == null || !isValidEntryName(name)) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid folder name\"}", keepAlive);
            return;
        }
        File dst = new File(dir, name);
        boolean ok = dst.exists() || dst.mkdirs();
        sendJson(out, 200, "{\"ok\":" + ok + "}", keepAlive);
    }

    private boolean isSameOrDescendant(File src, File destDir) {
        try {
            String s = src.getCanonicalPath();
            String d = destDir.getCanonicalPath();
            return d.equals(s) || d.startsWith(s + File.separator);
        } catch (Exception e) {
            return true;
        }
    }

    private void handleMove(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONArray arr = json.optJSONArray("paths");
        File destDir = resolveSdFile(json.optString("destDir"));
        if (destDir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid destination\"}", keepAlive);
            return;
        }
        if (!destDir.exists()) destDir.mkdirs();
        int moved = 0;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                File src = resolveSdFile(arr.optString(i));
                if (src == null || isSdRoot(src) || !src.exists()) continue;
                if (src.isDirectory() && isSameOrDescendant(src, destDir)) continue;
                File dst = uniqueTarget(destDir, src.getName(), false);
                if (src.renameTo(dst)) {
                    moved++;
                    scanFile(src);
                    scanFile(dst);
                } else {
                    long srcLen = src.isFile() ? src.length() : -1L;
                    copyRec(src, dst);
                    if (dst.exists() && (!src.isFile() || dst.length() == srcLen)) {
                        deleteRec(src);
                        moved++;
                        scanFile(src);
                        scanFile(dst);
                    }
                }
            }
        }
        sendJson(out, 200, "{\"ok\":true,\"moved\":" + moved + "}", keepAlive);
    }

    private void handleCopy(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONArray arr = json.optJSONArray("paths");
        File destDir = resolveSdFile(json.optString("destDir"));
        if (destDir == null) {
            sendJson(out, 403, "{\"ok\":false,\"error\":\"Invalid destination\"}", keepAlive);
            return;
        }
        if (!destDir.exists()) destDir.mkdirs();
        int copied = 0;
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                File src = resolveSdFile(arr.optString(i));
                if (src == null || isSdRoot(src) || !src.exists()) continue;
                if (src.isDirectory() && isSameOrDescendant(src, destDir)) continue;
                File dst = uniqueTarget(destDir, src.getName(), true);
                copyRec(src, dst);
                if (dst.exists()) {
                    copied++;
                    scanFile(dst);
                }
            }
        }
        sendJson(out, 200, "{\"ok\":true,\"copied\":" + copied + "}", keepAlive);
    }

    private void handleDisconnect(OutputStream out) throws Exception {
        this.authToken = "";
        ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE).edit()
                .putBoolean("paired_ok", false)
                .remove("pc_host")
                .remove("pc_name")
                .remove("token")
                .remove("remote_url")
                .remove("remote_edge_ip")
                .remove("pc_mac")
                .commit();
        MainActivity.notifyDisconnectedFromPc();
        ScreenMirrorService.stopProjectionCompletely(ctx);
        TalqaServerService.cancelAllKeepAlive(ctx);
        sendJson(out, 200, "{\"ok\":true}", false);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try { ctx.stopService(new Intent(ctx, TalqaServerService.class)); } catch (Exception ignored) {}
            }
        }, 120);
    }

    private boolean handleClipImage(BufferedInputStream in, long contentLen, String contentType, OutputStream out, boolean keepAlive) throws Exception {
        if (contentLen <= 0 || contentLen > 24L * 1024L * 1024L) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Invalid image size\"}", false);
            return false;
        }
        final boolean isJpg = contentType != null && contentType.toLowerCase(Locale.US).contains("jpeg");
        final String mime = isJpg ? "image/jpeg" : "image/png";
        final String ext = isJpg ? ".jpg" : ".png";
        final String cacheName = "pc_clip_latest" + ext;
        final String uniqueName = "PC_Shot_" + System.currentTimeMillis() + ext;

        // Stream directly to cache file (zero 24MB RAM array!)
        File cacheFile = new File(ctx.getCacheDir(), cacheName);
        File tmpCache = new File(ctx.getCacheDir(), cacheName + "." + System.nanoTime() + ".tmp");
        long rem = contentLen;
        byte[] buf = new byte[65536];
        FileOutputStream cfos = new FileOutputStream(tmpCache);
        try {
            while (rem > 0) {
                int rd = in.read(buf, 0, (int) Math.min(buf.length, rem));
                if (rd <= 0) break;
                cfos.write(buf, 0, rd);
                rem -= rd;
            }
            cfos.flush();
        } finally {
            try { cfos.close(); } catch (Exception ignored) {}
        }
        if (rem > 0) {
            tmpCache.delete();
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Truncated image\"}", false);
            return false;
        }
        if (cacheFile.exists()) cacheFile.delete();
        tmpCache.renameTo(cacheFile);

        // Save a brand-new timestamped entry into Pictures/TalqaPhone/ via MediaStore
        // so Gallery, WhatsApp, Gboard, and FashaKeyboard ALWAYS see a fresh image!
        File picDir = new File(SD_ROOT + "/Pictures/TalqaPhone");
        if (!picDir.exists()) picDir.mkdirs();
        String savedRealPath = new File(picDir, uniqueName).getAbsolutePath();
        Uri mediaUri = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, uniqueName);
                cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TalqaPhone/");
                cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                mediaUri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (mediaUri != null) {
                    OutputStream mos = cr.openOutputStream(mediaUri);
                    if (mos != null) {
                        FileInputStream fis = new FileInputStream(cacheFile);
                        try {
                            int r;
                            while ((r = fis.read(buf)) > 0) mos.write(buf, 0, r);
                            mos.flush();
                        } finally {
                            try { fis.close(); } catch (Exception ignored) {}
                            try { mos.close(); } catch (Exception ignored) {}
                        }
                    }
                    ContentValues doneCv = new ContentValues();
                    doneCv.put(MediaStore.Images.Media.IS_PENDING, 0);
                    cr.update(mediaUri, doneCv, null, null);
                    Cursor c = cr.query(mediaUri, new String[]{MediaStore.Images.Media.DATA}, null, null, null);
                    if (c != null) {
                        try {
                            if (c.moveToFirst() && c.getString(0) != null && !c.getString(0).isEmpty()) {
                                savedRealPath = c.getString(0);
                            }
                        } finally {
                            try { c.close(); } catch (Exception ignored) {}
                        }
                    }
                }
            } else {
                File pubDst = new File(picDir, uniqueName);
                copyFileStream(cacheFile, pubDst);
                savedRealPath = pubDst.getAbsolutePath();
                scanFile(pubDst);
            }
            pruneOldPcShots(picDir);
        } catch (Exception e) {
            Log.w(TAG, "MediaStore save pc shot failed: " + e.getMessage());
            try {
                File pubDst = new File(picDir, uniqueName);
                copyFileStream(cacheFile, pubDst);
                savedRealPath = pubDst.getAbsolutePath();
                scanFile(pubDst);
            } catch (Exception ignored) {}
        }

        // Clear last text dedup so re-copying previously-copied text after a screenshot still syncs!
        TalqaServerService.lastReceivedPcClip = "";
        TalqaServerService.lastSentClipToPc = "";
        // Use our own ClipProvider URI (grantUriPermissions=true) so Android 16 ClipboardService
        // can cleanly grant read access to WhatsApp/Gboard/Telegram without clearing the clip!
        final long clipTs = System.currentTimeMillis();
        final Uri clipUri = Uri.parse("content://com.talqaphone.app.clip/" + cacheName + "?t=" + clipTs);
        try {
            ctx.grantUriPermission("com.fasha.keyboard", clipUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        android.content.ClipDescription desc = new android.content.ClipDescription("TalqaPhone", new String[]{ mime });
        android.content.ClipData clip = new android.content.ClipData(desc, new android.content.ClipData.Item(clipUri));
        TalqaServerService.writeClipboardSilently(clip, null);

        // Notify FashaKeyboard directly via granted ClipProvider URI (works on Android 16 without READ_MEDIA_IMAGES!)
        try {
            ArrayList<String> uriList = new ArrayList<String>();
            uriList.add(clipUri.toString());
            ArrayList<String> pathList = new ArrayList<String>();
            pathList.add(savedRealPath);
            Intent bc = new Intent("com.fasha.keyboard.ACTION_TALQA_CLIP_IMAGES");
            bc.setPackage("com.fasha.keyboard");
            bc.putStringArrayListExtra("uris", uriList);
            bc.putStringArrayListExtra("paths", pathList);
            bc.putExtra("batch_id", "shot_" + clipTs);
            bc.setClipData(new android.content.ClipData(
                    new android.content.ClipDescription("TalqaPhone", new String[]{ mime }),
                    new android.content.ClipData.Item(clipUri)));
            bc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.sendBroadcast(bc);
        } catch (Exception ignored) {}
        sendJson(out, 200, "{\"ok\":true,\"path\":\"" + savedRealPath.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}", keepAlive);
        return keepAlive;
    }

    private static void pruneOldPcShots(File picDir) {
        try {
            File[] files = picDir.listFiles();
            if (files == null || files.length <= 12) return;
            List<File> shots = new ArrayList<File>();
            for (File f : files) {
                String n = f.getName();
                if (n.startsWith("pc_clip_latest")) {
                    try { f.delete(); } catch (Exception ignored) {}
                } else if (n.startsWith("PC_Shot_") && f.isFile()) {
                    shots.add(f);
                }
            }
            if (shots.size() <= 12) return;
            Collections.sort(shots, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = 12; i < shots.size(); i++) {
                try { shots.get(i).delete(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private static void copyFileStream(File src, File dst) throws IOException {
        FileInputStream fis = new FileInputStream(src);
        try {
            FileOutputStream fos = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[65536];
                int rd;
                while ((rd = fis.read(buf)) > 0) fos.write(buf, 0, rd);
                fos.flush();
            } finally {
                try { fos.close(); } catch (Exception ignored) {}
            }
        } finally {
            try { fis.close(); } catch (Exception ignored) {}
        }
    }

    private void handleClipText(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        final String text = json.optString("text", "");
        if (text.isEmpty()) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"Empty text\"}", keepAlive);
            return;
        }
        TalqaServerService.lastReceivedPcClip = text;
        TalqaServerService.lastSentClipToPc = "";
        android.content.ClipData clip = android.content.ClipData.newPlainText("TalqaPhone", text);
        TalqaServerService.writeClipboardSilently(clip, null);
        sendJson(out, 200, "{\"ok\":true}", keepAlive);
    }

    private static final java.util.concurrent.atomic.AtomicLong clipBatchSeq = new java.util.concurrent.atomic.AtomicLong(0L);
    private static final int MAX_CLIP_BATCH_ITEMS = 150;

    private static void pruneOldClipBatchFiles(File cacheDir, String keepPrefix) {
        try {
            File[] files = cacheDir.listFiles();
            if (files == null) return;
            List<File> batch = new ArrayList<File>();
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith("clip_batch_")) batch.add(f);
            }
            if (batch.size() <= MAX_CLIP_BATCH_ITEMS + 20) return;
            Collections.sort(batch, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = MAX_CLIP_BATCH_ITEMS + 20; i < batch.size(); i++) {
                File victim = batch.get(i);
                if (keepPrefix != null && victim.getName().startsWith(keepPrefix)) continue;
                try { victim.delete(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void handleClip(JSONObject json, OutputStream out, boolean keepAlive) throws Exception {
        JSONArray arr = json.optJSONArray("paths");
        if (arr == null || arr.length() == 0) {
            sendJson(out, 400, "{\"ok\":false}", keepAlive);
            return;
        }
        final ArrayList<File> files = new ArrayList<File>();
        int count = Math.min(arr.length(), MAX_CLIP_BATCH_ITEMS);
        for (int i = 0; i < count; i++) {
            String raw = arr.optString(i);
            if (raw == null || raw.isEmpty()) continue;
            File resolved = resolveSdFile(raw);
            if (resolved == null || !resolved.exists() || !resolved.isFile()) continue;
            files.add(resolved);
        }
        if (files.isEmpty()) {
            sendJson(out, 404, "{\"ok\":false,\"error\":\"No files found\"}", keepAlive);
            return;
        }

        // Stage all selected files into ClipProvider cache and grant read permission directly
        // to FashaKeyboard via ClipProvider URIs (fast, zero Gallery pollution, works on Android 16 without READ_MEDIA_IMAGES!)
        final long mySeq = clipBatchSeq.incrementAndGet();
        TalqaServerService.lastReceivedPcClip = "";
        TalqaServerService.lastSentClipToPc = "";
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File cacheDir = ctx.getCacheDir();
                    long ts = System.currentTimeMillis();
                    final String batchPrefix = "clip_batch_" + ts + "_";
                    final ArrayList<Uri> stagedUris = new ArrayList<Uri>();
                    final ArrayList<String> stagedUriStrings = new ArrayList<String>();
                    final ArrayList<String> fallbackPaths = new ArrayList<String>();
                    final java.util.LinkedHashSet<String> mimeSet = new java.util.LinkedHashSet<String>();

                    for (int i = 0; i < files.size(); i++) {
                        if (clipBatchSeq.get() != mySeq) return;
                        File src = files.get(i);
                        String mime = guessMime(src.getName());
                        long maxBytes = mime.startsWith("video/") ? (100L * 1024L * 1024L) : (40L * 1024L * 1024L);
                        if (src.length() <= 0L || src.length() > maxBytes) continue;
                        String low = src.getName().toLowerCase(Locale.US);
                        String ext = ".jpg";
                        int dot = low.lastIndexOf('.');
                        if (dot > 0 && dot < low.length() - 1) {
                            String e = low.substring(dot);
                            if (e.matches("\\.[a-z0-9]{2,5}")) ext = e;
                        }
                        String cacheName = batchPrefix + i + ext;
                        File dst = new File(cacheDir, cacheName);
                        copyFileStream(src, dst);
                        mimeSet.add(mime);
                        Uri clipUri = Uri.parse("content://com.talqaphone.app.clip/" + cacheName + "?t=" + ts + "_" + i);
                        stagedUris.add(clipUri);
                        stagedUriStrings.add(clipUri.toString());
                        fallbackPaths.add(src.getAbsolutePath());
                        try {
                            ctx.grantUriPermission("com.fasha.keyboard", clipUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        } catch (Exception grantErr) {
                            Log.w(TAG, "grantUriPermission failed for " + cacheName + ": " + grantErr.getMessage());
                        }
                    }
                    pruneOldClipBatchFiles(cacheDir, batchPrefix);
                    if (stagedUris.isEmpty() || clipBatchSeq.get() != mySeq) return;

                    // 1. Set Android primary clipboard with ALL N ClipProvider URIs (zero focus theft)
                    String[] mimes = mimeSet.toArray(new String[mimeSet.size()]);
                    android.content.ClipDescription desc = new android.content.ClipDescription("TalqaPhone", mimes);
                    android.content.ClipData clip = new android.content.ClipData(desc, new android.content.ClipData.Item(stagedUris.get(0)));
                    for (int i = 1; i < stagedUris.size(); i++) {
                        clip.addItem(new android.content.ClipData.Item(stagedUris.get(i)));
                    }
                    TalqaServerService.writeClipboardSilently(clip, null);

                    // 2. Notify FashaKeyboard directly with ALL ClipProvider URIs + ClipData URI read grants!
                    try {
                        android.content.ClipData bcClip = new android.content.ClipData(
                                new android.content.ClipDescription("TalqaPhone", mimes),
                                new android.content.ClipData.Item(stagedUris.get(0)));
                        for (int i = 1; i < stagedUris.size(); i++) {
                            bcClip.addItem(new android.content.ClipData.Item(stagedUris.get(i)));
                        }
                        Intent bc = new Intent("com.fasha.keyboard.ACTION_TALQA_CLIP_IMAGES");
                        bc.setPackage("com.fasha.keyboard");
                        bc.putStringArrayListExtra("uris", stagedUriStrings);
                        bc.putStringArrayListExtra("paths", fallbackPaths);
                        bc.putExtra("batch_id", String.valueOf(ts));
                        bc.setClipData(bcClip);
                        bc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        ctx.sendBroadcast(bc);
                    } catch (Exception bcErr) {
                        Log.w(TAG, "FashaKeyboard broadcast failed: " + bcErr.getMessage());
                    }
                    Log.i(TAG, "Pushed " + clip.getItemCount() + " ClipProvider URI(s) to clipboard + FashaKeyboard");
                } catch (Exception e) {
                    Log.w(TAG, "handleClip multi-URI push failed: " + e.getMessage());
                }
            }
        }, "TalqaMultiClip").start();

        sendJson(out, 200, "{\"ok\":true,\"count\":" + files.size() + "}", keepAlive);
    }

    private static void pruneOldPublicClips(File picDir) {
        try {
            File[] files = picDir.listFiles();
            if (files == null) return;
            List<File> clips = new ArrayList<File>();
            for (File f : files) {
                if (f.isFile() && f.getName().startsWith("Clip_")) clips.add(f);
            }
            if (clips.size() <= 20) return;
            Collections.sort(clips, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = 20; i < clips.size(); i++) {
                try { clips.get(i).delete(); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private File uniqueTarget(File dir, String name, boolean copyStyle) {
        File dst = new File(dir, name);
        if (!dst.exists()) return dst;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int n = 1;
        while (dst.exists()) {
            String suffix = copyStyle ? (n == 1 ? " - Copy" : " - Copy (" + n + ")") : " (" + n + ")";
            dst = new File(dir, stem + suffix + ext);
            n++;
        }
        return dst;
    }

    private void copyRec(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] ch = src.listFiles();
            if (ch != null) for (File c : ch) copyRec(c, new File(dst, c.getName()));
        } else {
            copyFileStream(src, dst);
        }
    }

    private void scanFile(File f) {
        try { MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()}, null, null); } catch (Exception ignored) {}
    }

    private String guessMime(String name) {
        String l = name.toLowerCase(Locale.US);
        if (l.endsWith(".jpg") || l.endsWith(".jpeg")) return "image/jpeg";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".webp")) return "image/webp";
        if (l.endsWith(".gif")) return "image/gif";
        if (l.endsWith(".mp4")) return "video/mp4";
        if (l.endsWith(".mkv")) return "video/x-matroska";
        if (l.endsWith(".mov")) return "video/quicktime";
        if (l.endsWith(".webm")) return "video/webm";
        if (l.endsWith(".pdf")) return "application/pdf";
        if (l.endsWith(".mp3")) return "audio/mpeg";
        if (l.endsWith(".m4a")) return "audio/mp4";
        return "application/octet-stream";
    }

    private void sendThumb(OutputStream out, byte[] data, boolean keepAlive) throws IOException {
        String hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + data.length +
                "\r\nCache-Control: public, max-age=31536000, immutable\r\nConnection: " +
                (keepAlive ? "keep-alive\r\nKeep-Alive: timeout=25, max=200" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private void sendJson(OutputStream out, int code, String json, boolean keepAlive) throws IOException {
        sendSimple(out, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8), keepAlive);
    }

    private void sendSimple(OutputStream out, int code, String contentType, byte[] data, boolean keepAlive) throws IOException {
        String reason = "OK";
        if (code == 204) reason = "No Content";
        else if (code == 400) reason = "Bad Request";
        else if (code == 401) reason = "Unauthorized";
        else if (code == 403) reason = "Forbidden";
        else if (code == 404) reason = "Not Found";
        else if (code == 409) reason = "Conflict";
        else if (code == 410) reason = "Gone";
        else if (code == 413) reason = "Payload Too Large";
        else if (code == 414) reason = "URI Too Long";
        else if (code == 416) reason = "Range Not Satisfiable";
        else if (code == 431) reason = "Request Header Fields Too Large";
        else if (code == 503) reason = "Service Unavailable";
        else if (code >= 500) reason = "Internal Server Error";
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + contentType +
                "\r\nContent-Length: " + data.length + "\r\nConnection: " +
                (keepAlive ? "keep-alive\r\nKeep-Alive: timeout=25, max=200" : "close") + "\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static class LineTooLongException extends IOException {}

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') {
                baos.write(b);
                if (baos.size() > MAX_LINE_LEN) throw new LineTooLongException();
            }
        }
        if (b == -1 && baos.size() == 0) return null;
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private byte[] readFixed(InputStream in, int len) throws IOException {
        if (len <= 0) return new byte[0];
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int rd = in.read(buf, off, len - off);
            if (rd <= 0) break;
            off += rd;
        }
        return (off == len) ? buf : Arrays.copyOf(buf, off);
    }

    private void parseQuery(String qs, Map<String, String> out) {
        for (String pair : qs.split("&")) {
            int idx = pair.indexOf('=');
            try {
                if (idx > 0) {
                    String k = URLDecoder.decode(pair.substring(0, idx).replace("+", "%2B"), "UTF-8");
                    String v = URLDecoder.decode(pair.substring(idx + 1).replace("+", "%2B"), "UTF-8");
                    out.put(k, v);
                }
            } catch (Exception ignored) {}
        }
    }
}
