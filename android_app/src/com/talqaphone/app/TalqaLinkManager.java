package com.talqaphone.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Clean, self-contained PC <-> Phone Wi-Fi/USB link state machine:
 * - Scoped LAN/Wi-Fi/Ethernet/USB NetworkCallback
 * - Bidirectional UDP LAN Auto-Discovery (outbound 8781 + inbound 8782)
 * - 2-worker Persistent Reverse Tunnel Pool with fast backoff
 * - Adaptive Heartbeat (6s connected / 15s searching) + 30m update check
 * - WakeLock + Low-Latency WifiLock + Screen-On instant reconnect
 */
public class TalqaLinkManager {
    private static final String TAG = "TalqaLink";
    private static final int UDP_PC_PORT = 8781;
    private static final int UDP_PHONE_PORT = 8782;
    private static final int TUNNEL_WORKERS = 8;

    public static final int STATE_UNPAIRED = 0;
    public static final int STATE_NO_WIFI = 1;
    public static final int STATE_SEARCHING = 2;
    public static final int STATE_CONNECTED = 3;

    public interface Callbacks {
        void onStateChanged(int state, String pcHost);
        void onUpdateAvailable(String appVer, String apkUrl);
    }

    private final Context ctx;
    private final HttpFileServer httpServer;
    private final Callbacks callbacks;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService linkExec = Executors.newSingleThreadExecutor();
    private final Set<Socket> activeTunnels = Collections.synchronizedSet(new HashSet<Socket>());
    private final List<Thread> tunnelThreads = Collections.synchronizedList(new ArrayList<Thread>());
    private final AtomicBoolean heartbeatInFlight = new AtomicBoolean(false);
    private final Object lockMonitor = new Object();

    private volatile boolean alive = false;
    private volatile boolean isLanConnected = true;
    private volatile boolean isInternetConnected = true;
    private volatile boolean usingRemoteCloud = false;
    private volatile boolean pcReachable = false;
    private volatile int currentState = STATE_SEARCHING;
    private volatile boolean lastNotifiedCloud = false;
    private volatile int hbFailStreak = 0;
    private volatile long lastUdpDiscoverTs = 0L;
    private volatile long lastRdvDiscoverTs = 0L;
    private volatile long lastUpdateCheckTs = 0L;
    private volatile long lastCloudLanProbeAt = 0L;
    private volatile long lastTunnelDropProbeTs = 0L;
    private volatile int lastNotifiedApkVer = -1;
    private static volatile boolean globalRemoteCloud = false;

    public static String getActivePcBaseUrl(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String remoteUrl = prefs.getString("remote_url", "").trim();
        String pcHost = prefs.getString("pc_host", "").trim();
        int pcPort = prefs.getInt("pc_port", 8780);
        if (globalRemoteCloud && remoteUrl.startsWith("https://")) {
            return remoteUrl.endsWith("/") ? remoteUrl.substring(0, remoteUrl.length() - 1) : remoteUrl;
        }
        if (!pcHost.isEmpty()) {
            return "http://" + pcHost + ":" + pcPort;
        }
        if (remoteUrl.startsWith("https://")) {
            return remoteUrl.endsWith("/") ? remoteUrl.substring(0, remoteUrl.length() - 1) : remoteUrl;
        }
        return "";
    }

    private ConnectivityManager connMgr;
    private ConnectivityManager.NetworkCallback netCallback;
    private ConnectivityManager.NetworkCallback wifiNetCallback;
    private BroadcastReceiver screenReceiver;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private DatagramSocket udpResponderSock;
    private Thread udpResponderThread;

    private final Runnable heartbeatTask = new Runnable() {
        @Override
        public void run() {
            if (!alive) return;
            if ((isInternetConnected || isLanConnected) && !linkExec.isShutdown()) {
                if (heartbeatInFlight.compareAndSet(false, true)) {
                    try {
                        linkExec.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    sendHeartbeatAndMaybeCheckUpdate();
                                } finally {
                                    heartbeatInFlight.set(false);
                                }
                            }
                        });
                    } catch (Exception e) {
                        heartbeatInFlight.set(false);
                    }
                }
            }
            mainHandler.postDelayed(this, pcReachable ? 3000L : 2500L);
        }
    };

    public TalqaLinkManager(Context context, HttpFileServer server, Callbacks cb) {
        this.ctx = context.getApplicationContext();
        this.httpServer = server;
        this.callbacks = cb;
    }

    public int getState() {
        return currentState;
    }

    public boolean isPcReachable() {
        return pcReachable;
    }

    public synchronized void start() {
        if (alive) return;
        alive = true;
        initNetworkCallback();
        registerScreenWakeReceiver();
        startUdpPhoneResponder();
        startReverseTunnelPool();

        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        boolean paired = !prefs.getString("token", "").isEmpty()
                && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty());
        if (!paired) {
            updateState(STATE_UNPAIRED, "");
        } else if (!isInternetConnected && !isLanConnected) {
            updateState(STATE_NO_WIFI, prefs.getString("pc_host", ""));
        } else {
            updatePowerLocks(true);
            updateState(STATE_SEARCHING, prefs.getString("pc_host", ""));
        }
        mainHandler.removeCallbacks(heartbeatTask);
        mainHandler.postDelayed(heartbeatTask, 250L);
    }

    public synchronized void stop() {
        alive = false;
        mainHandler.removeCallbacksAndMessages(null);
        try { if (screenReceiver != null) ctx.unregisterReceiver(screenReceiver); } catch (Exception ignored) {}
        screenReceiver = null;
        try { if (connMgr != null && netCallback != null) connMgr.unregisterNetworkCallback(netCallback); } catch (Exception ignored) {}
        netCallback = null;
        try { if (connMgr != null && wifiNetCallback != null) connMgr.unregisterNetworkCallback(wifiNetCallback); } catch (Exception ignored) {}
        wifiNetCallback = null;
        try { if (udpResponderSock != null) udpResponderSock.close(); } catch (Exception ignored) {}
        udpResponderSock = null;
        closeAllTunnels();
        synchronized (tunnelThreads) {
            for (Thread t : tunnelThreads) {
                try { t.interrupt(); } catch (Exception ignored) {}
            }
            tunnelThreads.clear();
        }
        if (udpResponderThread != null) { try { udpResponderThread.interrupt(); } catch (Exception ignored) {} udpResponderThread = null; }
        try { linkExec.shutdownNow(); } catch (Exception ignored) {}
        updatePowerLocks(false);
    }

    public void onCredentialsUpdated() {
        if (!alive) return;
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String pcHost = prefs.getString("pc_host", "");
        String remoteUrl = prefs.getString("remote_url", "");
        String token = prefs.getString("token", "");
        if (token.isEmpty() || (pcHost.isEmpty() && remoteUrl.isEmpty())) {
            pcReachable = false;
            closeAllTunnels();
            updatePowerLocks(false);
            updateState(STATE_UNPAIRED, "");
            return;
        }
        updatePowerLocks(true);
        reconnectNow();
    }

    public void reconnectNow() {
        if (!alive || linkExec.isShutdown()) return;
        try {
        linkExec.execute(new Runnable() {
            @Override
            public void run() {
                isLanConnected = checkLanUpNow();
                isInternetConnected = checkAnyInternetUpNow();
                SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                String pcHost = prefs.getString("pc_host", "");
                String remoteUrl = prefs.getString("remote_url", "");
                String token = prefs.getString("token", "");
                if (token.isEmpty() || (pcHost.isEmpty() && remoteUrl.isEmpty())) {
                    updateState(STATE_UNPAIRED, "");
                    return;
                }
                if (!isLanConnected && !isInternetConnected) {
                    pcReachable = false;
                    updateState(STATE_NO_WIFI, pcHost);
                    return;
                }
                updatePowerLocks(true);
                if (!pcReachable) {
                    closeAllTunnels();
                    if (isLanConnected) discoverPcOverUdp();
                }
                sendHeartbeatAndMaybeCheckUpdate();
            }
        });
        } catch (Exception ignored) {}
    }

    private void updateState(final int newState, final String pcHost) {
        boolean cloudNow = usingRemoteCloud;
        if (currentState == newState && !(newState == STATE_CONNECTED && lastNotifiedCloud != cloudNow)) return;
        currentState = newState;
        lastNotifiedCloud = cloudNow;
        if (callbacks != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try { callbacks.onStateChanged(newState, pcHost); } catch (Exception ignored) {}
                }
            });
        }
    }

    private void updatePowerLocks(boolean acquire) {
        synchronized (lockMonitor) {
            try {
                if (acquire && alive && (isLanConnected || isInternetConnected)) {
                    if (wakeLock == null) {
                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                        if (pm != null) {
                            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TalqaPhone:WiFiSrv");
                            wakeLock.setReferenceCounted(false);
                        }
                    }
                    if (wakeLock != null) wakeLock.acquire(15 * 60 * 1000L);

                    if (wifiLock == null) {
                        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                        if (wm != null) {
                            int mode = (Build.VERSION.SDK_INT >= 29)
                                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                            wifiLock = wm.createWifiLock(mode, "TalqaPhone:WiFiLock");
                            wifiLock.setReferenceCounted(false);
                        }
                    }
                    if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
                } else {
                    if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
                    if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                }
            } catch (Exception ignored) {}
        }
    }

    private void initNetworkCallback() {
        try {
            connMgr = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (connMgr == null) return;
            isLanConnected = checkLanUpNow();
            isInternetConnected = checkAnyInternetUpNow();
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    boolean prevLan = isLanConnected;
                    isLanConnected = checkLanUpNow();
                    isInternetConnected = true;
                    updatePowerLocks(true);
                    if (isLanConnected && !prevLan && usingRemoteCloud) {
                        // Returned to Wi-Fi LAN -> re-probe LAN immediately!
                        closeAllTunnels();
                    }
                    reconnectNow();
                }

                @Override
                public void onLost(Network network) {
                    isLanConnected = checkLanUpNow();
                    isInternetConnected = checkAnyInternetUpNow();
                    if (!isLanConnected && !isInternetConnected) {
                        pcReachable = false;
                        updatePowerLocks(false);
                        closeAllTunnels();
                        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                        updateState(STATE_NO_WIFI, prefs.getString("pc_host", ""));
                    } else {
                        // Network switched (e.g. Wi-Fi -> 4G/5G or 4G -> Wi-Fi): fail over seamlessly!
                        closeAllTunnels();
                        reconnectNow();
                    }
                }
            };
            connMgr.registerNetworkCallback(req, netCallback);

            NetworkRequest wifiReq = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            wifiNetCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    isLanConnected = true;
                    hbFailStreak = 0;
                    lastUdpDiscoverTs = 0L;
                    updatePowerLocks(true);
                    reconnectNow();
                }

                @Override
                public void onLost(Network network) {
                    isLanConnected = checkLanUpNow();
                    isInternetConnected = checkAnyInternetUpNow();
                    if (!isLanConnected && !isInternetConnected) {
                        pcReachable = false;
                        closeAllTunnels();
                        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                        updateState(STATE_NO_WIFI, prefs.getString("pc_host", ""));
                        return;
                    }
                    if (!isLanConnected) {
                        closeAllTunnels();
                        reconnectNow();
                    }
                }
            };
            connMgr.registerNetworkCallback(wifiReq, wifiNetCallback);
        } catch (Exception e) {
            isLanConnected = true;
            isInternetConnected = true;
        }
    }

    private boolean checkAnyInternetUpNow() {
        try {
            if (connMgr == null) return true;
            Network active = connMgr.getActiveNetwork();
            if (active != null) {
                NetworkCapabilities caps = connMgr.getNetworkCapabilities(active);
                if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    return true;
                }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                Network[] all = connMgr.getAllNetworks();
                if (all != null) {
                    for (Network n : all) {
                        NetworkCapabilities caps = connMgr.getNetworkCapabilities(n);
                        if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private boolean checkLanUpNow() {
        try {
            if (connMgr == null) return true;
            Network active = connMgr.getActiveNetwork();
            if (active != null) {
                NetworkCapabilities caps = connMgr.getNetworkCapabilities(active);
                if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_USB))) {
                    return true;
                }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                Network[] all = connMgr.getAllNetworks();
                if (all != null) {
                    for (Network n : all) {
                        NetworkCapabilities caps = connMgr.getNetworkCapabilities(n);
                        if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                                || caps.hasTransport(NetworkCapabilities.TRANSPORT_USB))) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private void registerScreenWakeReceiver() {
        try {
            screenReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    reconnectNow();
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                ctx.registerReceiver(screenReceiver, f);
            }
        } catch (Exception ignored) {}
    }

    private void closeAllTunnels() {
        List<Socket> copy;
        synchronized (activeTunnels) {
            copy = new ArrayList<Socket>(activeTunnels);
        }
        for (Socket s : copy) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private void startReverseTunnelPool() {
        for (int i = 0; i < TUNNEL_WORKERS; i++) {
            final int workerIdx = i;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() { runTunnelWorker(workerIdx); }
            }, "TalqaTunnel-" + i);
            t.setDaemon(true);
            tunnelThreads.add(t);
            t.start();
        }
    }

    private void runTunnelWorker(int workerIdx) {
        int backoffMs = 500;
        int failCount = 0;
        while (alive) {
            Socket s = null;
            boolean handedOff = false;
            try {
                if (!isLanConnected && !isInternetConnected) {
                    Thread.sleep(1500);
                    continue;
                }
                SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                String pcHost = prefs.getString("pc_host", "");
                int pcPort = prefs.getInt("pc_port", 8780);
                String remoteUrl = prefs.getString("remote_url", "");
                String token = prefs.getString("token", "");
                if (token == null || token.isEmpty() || httpServer == null || (pcHost.isEmpty() && remoteUrl.isEmpty())) {
                    Thread.sleep(2000);
                    continue;
                }

                boolean useRemote = usingRemoteCloud || !isLanConnected || pcHost.isEmpty();
                if (!useRemote) {
                    // Direct fast LAN tunnel
                    s = new Socket();
                    activeTunnels.add(s);
                    s.connect(new InetSocketAddress(pcHost, pcPort), 2500);
                    s.setTcpNoDelay(true);
                    s.setKeepAlive(true);
                    s.setSoTimeout(5000);

                    String req = "GET /tunnel HTTP/1.1\r\n" +
                            "Host: " + pcHost + ":" + pcPort + "\r\n" +
                            "X-Talqa-Token: " + token + "\r\n" +
                            "X-Talqa-Name: " + Build.MODEL + "\r\n" +
                            "Upgrade: talqa-tunnel\r\n" +
                            "Connection: Upgrade\r\n\r\n";
                    OutputStream os = s.getOutputStream();
                    os.write(req.getBytes(StandardCharsets.US_ASCII));
                    os.flush();

                    PushbackInputStream pb = new PushbackInputStream(s.getInputStream(), 1);
                    StringBuilder hdr = new StringBuilder();
                    int b;
                    int state = 0;
                    while ((b = pb.read()) != -1) {
                        hdr.append((char) b);
                        if (hdr.length() > 2048) break;
                        if (state == 0 && b == '\r') state = 1;
                        else if (state == 1 && b == '\n') state = 2;
                        else if (state == 2 && b == '\r') state = 3;
                        else if (state == 3 && b == '\n') break;
                        else state = 0;
                    }
                    if (!hdr.toString().startsWith("HTTP/1.1 101")) {
                        Thread.sleep(backoffMs);
                        backoffMs = Math.min(backoffMs * 2, 3000);
                        continue;
                    }
                    backoffMs = 500;
                    failCount = 0;
                    usingRemoteCloud = false;
                    globalRemoteCloud = false;
                    pcReachable = true;
                    updatePowerLocks(true);
                    updateState(STATE_CONNECTED, pcHost);

                    s.setSoTimeout(45000);
                    int first = pb.read();
                    if (first >= 0) {
                        pb.unread(first);
                        handedOff = true;
                        httpServer.submitTunnelClient(s, pb);
                    }
                } else {
                    // Remote Internet Cloud WebSocket Tunnel (works over ANY 4G/5G / Wi-Fi!)
                    if (remoteUrl == null || !remoteUrl.startsWith("https://")) {
                        if (workerIdx == 0) {
                            remoteUrl = discoverRemoteUrlThrottled(token, false);
                        }
                        if (remoteUrl == null || !remoteUrl.startsWith("https://")) {
                            Thread.sleep(2500);
                            continue;
                        }
                    }
                    URL ru = new URL(remoteUrl);
                    String rHost = ru.getHost();
                    int rPort = ru.getPort() > 0 ? ru.getPort() : 443;
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    WsTunnelSocket ws = WsTunnelSocket.connect(rHost, edgeIp, rPort, true, "/ws-tunnel", token, Build.MODEL, 7000);
                    s = ws;
                    activeTunnels.add(s);
                    backoffMs = 800;
                    failCount = 0;
                    usingRemoteCloud = true;
                    globalRemoteCloud = true;
                    pcReachable = true;
                    updatePowerLocks(true);
                    updateState(STATE_CONNECTED, "Cloud");

                    ws.setSoTimeout(70000);
                    PushbackInputStream pb = new PushbackInputStream(ws.getInputStream(), 1);
                    int first = pb.read();
                    if (first >= 0) {
                        pb.unread(first);
                        handedOff = true;
                        httpServer.submitTunnelClient(ws, pb);
                    }
                }
            } catch (SocketTimeoutException ste) {
                backoffMs = 300;
            } catch (Exception e) {
                failCount++;
                if (workerIdx == 0) {
                    Log.w(TAG, "Tunnel error (" + (usingRemoteCloud ? "Cloud" : "LAN") + "): " + e.getMessage());
                    SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                    String token = prefs.getString("token", "");
                    if (!usingRemoteCloud && failCount >= 2) {
                        long now = System.currentTimeMillis();
                        if (isLanConnected && now - lastUdpDiscoverTs > 8000L) {
                            lastUdpDiscoverTs = now;
                            if (!discoverPcOverUdp()) {
                                // LAN PC unreachable (probably on another Wi-Fi!) -> switch to Remote Cloud!
                                usingRemoteCloud = true;
                                globalRemoteCloud = true;
                            }
                        } else if (!isLanConnected) {
                            usingRemoteCloud = true;
                            globalRemoteCloud = true;
                        }
                    } else if (usingRemoteCloud && failCount >= 2 && !token.isEmpty()) {
                        discoverRemoteUrlThrottled(token, failCount >= 3);
                    }
                }
                try { Thread.sleep(backoffMs); } catch (InterruptedException ignored) {}
                backoffMs = Math.min(backoffMs * 2, 5000);
            } finally {
                if (s != null) activeTunnels.remove(s);
                if (!handedOff && s != null) {
                    try { s.close(); } catch (Exception ignored) {}
                }
                if (alive && activeTunnels.isEmpty() && pcReachable) {
                    long now = System.currentTimeMillis();
                    if (now - lastTunnelDropProbeTs > 1200L) {
                        lastTunnelDropProbeTs = now;
                        reconnectNow();
                    }
                }
            }
        }
    }

    private synchronized String discoverRemoteUrlThrottled(String token, boolean forceWake) {
        long now = System.currentTimeMillis();
        if (!forceWake && (now - lastRdvDiscoverTs) < 8000L) {
            return ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE).getString("remote_url", "");
        }
        lastRdvDiscoverTs = now;
        RemoteRendezvous.Endpoint ep = RemoteRendezvous.discoverLatestEndpoint(token, forceWake);
        if (ep != null && ep.url != null && ep.url.startsWith("https://")) {
            SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
            String old = prefs.getString("remote_url", "");
            SharedPreferences.Editor ed = prefs.edit().putString("remote_url", ep.url);
            if (!ep.edgeIp.isEmpty()) ed.putString("remote_edge_ip", ep.edgeIp);
            ed.apply();
            if (!ep.url.equals(old)) {
                Log.i(TAG, "E2EE Rendezvous updated Remote Cloud URL -> " + ep.url + " (" + ep.edgeIp + ")");
            }
            return ep.url;
        }
        return null;
    }

    // Inbound UDP 8782 listener: PC broadcasts TALQA_FIND_PHONE|<hash>|<port>|<pcIp>
    private void startUdpPhoneResponder() {
        udpResponderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (alive) {
                    DatagramSocket ds = null;
                    try {
                        ds = new DatagramSocket(null);
                        ds.setReuseAddress(true);
                        ds.bind(new InetSocketAddress("0.0.0.0", UDP_PHONE_PORT));
                        udpResponderSock = ds;
                        byte[] buf = new byte[512];
                        while (alive && !ds.isClosed()) {
                            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                            ds.receive(pkt);
                            String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8).trim();
                            if (!txt.startsWith("TALQA_FIND_PHONE|")) continue;
                            SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                            String token = prefs.getString("token", "");
                            if (token == null || token.isEmpty()) continue;
                            String[] parts = txt.split("\\|");
                            if (parts.length < 6) continue;
                            if (!constantTimeEquals(sha256Hex16(token), parts[1].trim())) continue;

                            int newPort = parsePort(parts[2].trim(), 8780);
                            String rawPcIp = parts[3].trim();
                            String pktIp = pkt.getAddress().getHostAddress();
                            String newPcIp = (!rawPcIp.isEmpty()) ? rawPcIp : pktIp;
                            String nonce = parts[4].trim();
                            String mac = parts[5].trim();
                            if (nonce.isEmpty() || !isPrivateLanIp(newPcIp)) continue;
                            String expectedMac = hmacHex32(token, "FIND|" + newPort + "|" + rawPcIp + "|" + nonce);
                            if (!constantTimeEquals(expectedMac, mac)) continue;

                            if (newPcIp != null && !newPcIp.isEmpty()) {
                                String oldIp = prefs.getString("pc_host", "");
                                int oldPort = prefs.getInt("pc_port", 8780);
                                if (!newPcIp.equals(oldIp) || newPort != oldPort) {
                                    prefs.edit().putString("pc_host", newPcIp).putInt("pc_port", newPort).apply();
                                    Log.i(TAG, "PC discovered phone -> updated PC to " + newPcIp + ":" + newPort);
                                    closeAllTunnels();
                                }
                            }
                            String myIp = getLocalLanIp();
                            if (myIp == null) myIp = "";
                            String replyMac = hmacHex32(token, "PHONE|" + HttpFileServer.PORT + "|" + myIp + "|" + nonce);
                            byte[] reply = ("TALQA_PHONE_HERE|" + HttpFileServer.PORT + "|" + Build.MODEL + "|" + myIp + "|" + nonce + "|" + replyMac).getBytes(StandardCharsets.UTF_8);
                            DatagramPacket rp = new DatagramPacket(reply, reply.length, pkt.getAddress(), pkt.getPort());
                            ds.send(rp);
                            reconnectNow();
                        }
                    } catch (Exception ignored) {
                        try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
                    } finally {
                        if (ds != null) try { ds.close(); } catch (Exception ignored) {}
                    }
                }
            }
        }, "TalqaUdpPhone");
        udpResponderThread.setDaemon(true);
        udpResponderThread.start();
    }

    private synchronized boolean discoverPcOverUdp() {
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String token = prefs.getString("token", "");
        if (token == null || token.isEmpty() || !isLanConnected) return false;
        DatagramSocket ds = null;
        try {
            String nonce = randomNonce16();
            String discMac = hmacHex32(token, "DISCOVER|" + nonce);
            byte[] msg = ("TALQA_DISCOVER|" + sha256Hex16(token) + "|" + nonce + "|" + discMac).getBytes(StandardCharsets.UTF_8);
            ds = new DatagramSocket();
            ds.setBroadcast(true);
            ds.setSoTimeout(1500);
            try {
                ds.send(new DatagramPacket(msg, msg.length, InetAddress.getByName("255.255.255.255"), UDP_PC_PORT));
            } catch (Exception ignored) {}
            try {
                Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
                if (nics != null) {
                    for (NetworkInterface nic : Collections.list(nics)) {
                        if (!nic.isUp() || nic.isLoopback()) continue;
                        for (java.net.InterfaceAddress ia : nic.getInterfaceAddresses()) {
                            InetAddress bcast = ia.getBroadcast();
                            if (bcast instanceof Inet4Address) {
                                try {
                                    ds.send(new DatagramPacket(msg, msg.length, bcast, UDP_PC_PORT));
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}

            byte[] rx = new byte[512];
            long deadline = System.currentTimeMillis() + 1500L;
            while (System.currentTimeMillis() < deadline) {
                int rem = (int) Math.max(100L, deadline - System.currentTimeMillis());
                ds.setSoTimeout(rem);
                DatagramPacket resp = new DatagramPacket(rx, rx.length);
                ds.receive(resp);
                String reply = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8).trim();
                if (!reply.startsWith("TALQA_HERE|")) continue;
                String[] parts = reply.split("\\|", 6);
                if (parts.length < 6) continue;
                int newPort = parsePort(parts[1].trim(), 8780);
                String pcName = parts[2].trim();
                String rawIp = parts[3].trim();
                String rNonce = parts[4].trim();
                String rMac = parts[5].trim();
                if (!nonce.equals(rNonce)) continue;
                String newIp = !rawIp.isEmpty() ? rawIp : resp.getAddress().getHostAddress();
                if (!isPrivateLanIp(newIp)) continue;
                String expectedMac = hmacHex32(token, "HERE|" + newPort + "|" + rawIp + "|" + rNonce);
                if (!constantTimeEquals(expectedMac, rMac)) continue;

                String oldIp = prefs.getString("pc_host", "");
                int oldPort = prefs.getInt("pc_port", 8780);
                SharedPreferences.Editor ed = prefs.edit()
                        .putString("pc_host", newIp)
                        .putInt("pc_port", newPort);
                if (!pcName.isEmpty()) ed.putString("pc_name", pcName);
                ed.apply();
                if (!newIp.equals(oldIp) || newPort != oldPort) {
                    Log.i(TAG, "UDP Auto-Discovery updated PC -> " + newIp + ":" + newPort);
                    closeAllTunnels();
                }
                return true;
            }
        } catch (Exception ignored) {
        } finally {
            if (ds != null) try { ds.close(); } catch (Exception ignored) {}
        }
        return false;
    }

    private boolean postHeartbeatToUrl(String baseUrl, String token, boolean isRemote) {
        if (baseUrl == null || baseUrl.isEmpty()) return false;
        String payload = isRemote ? "{\"remote\":true}" : "{}";
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String edgeIp = isRemote ? prefs.getString("remote_edge_ip", "") : "";
        RemoteRendezvous.HttpResp r = RemoteRendezvous.httpRequestWithDnsFallback(
                "POST",
                baseUrl + "/api/phone-heartbeat",
                edgeIp,
                token,
                "application/json",
                payload.getBytes(StandardCharsets.UTF_8),
                isRemote ? 5000 : 1800,
                isRemote ? 5500 : 2000
        );
        if (r.code == 200 && r.body != null && r.body.length > 2) {
            try {
                org.json.JSONObject j = new org.json.JSONObject(new String(r.body, StandardCharsets.UTF_8));
                String rUrl = j.optString("remoteUrl", "").trim();
                String rIp = j.optString("remoteEdgeIp", "").trim();
                String mac = j.optString("pcMac", "").trim();
                SharedPreferences.Editor ed = prefs.edit();
                boolean changed = false;
                if (rUrl.startsWith("https://") && !rUrl.equals(prefs.getString("remote_url", ""))) {
                    ed.putString("remote_url", rUrl);
                    changed = true;
                }
                if (!rIp.isEmpty() && !rIp.equals(prefs.getString("remote_edge_ip", ""))) {
                    ed.putString("remote_edge_ip", rIp);
                    changed = true;
                }
                if (!mac.isEmpty() && !mac.equals(prefs.getString("pc_mac", ""))) {
                    ed.putString("pc_mac", mac);
                    changed = true;
                }
                if (changed) ed.apply();
            } catch (Exception ignored) {}
        }
        return r.code == 200;
    }

    private void sendHeartbeatAndMaybeCheckUpdate() {
        SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
        String pcHost = prefs.getString("pc_host", "");
        int pcPort = prefs.getInt("pc_port", 8780);
        String remoteUrl = prefs.getString("remote_url", "");
        String token = prefs.getString("token", "");
        if (token.isEmpty() || (pcHost.isEmpty() && remoteUrl.isEmpty())) {
            updateState(STATE_UNPAIRED, "");
            return;
        }
        isLanConnected = checkLanUpNow();
        isInternetConnected = checkAnyInternetUpNow();
        if (!isLanConnected && !isInternetConnected) {
            pcReachable = false;
            hbFailStreak = 0;
            closeAllTunnels();
            updateState(STATE_NO_WIFI, pcHost);
            return;
        }

        // 1. Always prefer direct LAN whenever on Wi-Fi/Ethernet and LAN PC responds
        boolean lanOk = false;
        if (isLanConnected && !pcHost.isEmpty()) {
            lanOk = postHeartbeatToUrl("http://" + pcHost + ":" + pcPort, token, false);
        }

        updatePowerLocks(true);
        if (lanOk) {
            boolean switchedFromCloud = usingRemoteCloud;
            hbFailStreak = 0;
            usingRemoteCloud = false;
            globalRemoteCloud = false;
            pcReachable = true;
            if (switchedFromCloud) closeAllTunnels();
            updateState(STATE_CONNECTED, pcHost);
        } else {
            // 2. Not on home LAN (4G/5G or different Wi-Fi) -> seamless Remote Cloud heartbeat!
            long nowMs = System.currentTimeMillis();
            if (isLanConnected && (!pcReachable || usingRemoteCloud)
                    && (nowMs - lastUdpDiscoverTs > (pcReachable ? 30000L : 4000L))) {
                lastUdpDiscoverTs = nowMs;
                if (discoverPcOverUdp()) {
                    pcHost = prefs.getString("pc_host", "");
                    pcPort = prefs.getInt("pc_port", 8780);
                    if (postHeartbeatToUrl("http://" + pcHost + ":" + pcPort, token, false)) {
                        hbFailStreak = 0;
                        usingRemoteCloud = false;
                        globalRemoteCloud = false;
                        pcReachable = true;
                        updateState(STATE_CONNECTED, pcHost);
                        return;
                    }
                }
            }

            boolean cloudOk = false;
            if (remoteUrl.startsWith("https://")) {
                cloudOk = postHeartbeatToUrl(remoteUrl, token, true);
            }
            if (!cloudOk) {
                String fresh = discoverRemoteUrlThrottled(token, remoteUrl.startsWith("https://"));
                if (fresh != null && fresh.startsWith("https://")) {
                    remoteUrl = fresh;
                    cloudOk = postHeartbeatToUrl(remoteUrl, token, true);
                }
            }

            if (cloudOk) {
                boolean switchedToCloud = !usingRemoteCloud;
                hbFailStreak = 0;
                usingRemoteCloud = true;
                globalRemoteCloud = true;
                pcReachable = true;
                if (switchedToCloud) closeAllTunnels();
                updateState(STATE_CONNECTED, "Cloud");
            } else {
                hbFailStreak++;
                if (hbFailStreak >= 1) {
                    pcReachable = false;
                    updateState(STATE_SEARCHING, pcHost);
                }
                return;
            }
        }

        long now = System.currentTimeMillis();
        if (lastUpdateCheckTs != 0L && (now - lastUpdateCheckTs) < 900000L) return;
        lastUpdateCheckTs = now;

        HttpURLConnection conn = null;
        try {
            int myVerCode = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
            int bestCode = 0;
            String bestVer = "";
            String bestUrl = "";

            if (!usingRemoteCloud && !pcHost.isEmpty()) {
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
                    if (conn != null) { conn.disconnect(); conn = null; }
                }
            } else if (usingRemoteCloud && remoteUrl.startsWith("https://")) {
                try {
                    String edgeIp = prefs.getString("remote_edge_ip", "").trim();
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

            if (bestCode <= myVerCode) {
                try {
                    URL ghUrl = new URL("https://raw.githubusercontent.com/hmaki1993/TalqaPhone/main/version.json?t=" + now);
                    conn = (HttpURLConnection) ghUrl.openConnection();
                    conn.setConnectTimeout(4500);
                    conn.setReadTimeout(4500);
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
                    if (conn != null) { conn.disconnect(); conn = null; }
                }
            }

            if (bestCode > myVerCode && bestCode != lastNotifiedApkVer && !bestUrl.isEmpty()) {
                lastNotifiedApkVer = bestCode;
                if (callbacks != null) callbacks.onUpdateAvailable(bestVer, bestUrl);
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static int parsePort(String s, int def) {
        try {
            int p = Integer.parseInt(s);
            return (p > 0 && p < 65536) ? p : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean isPrivateLanIp(String ip) {
        if (ip == null || ip.isEmpty()) return false;
        String[] segs = ip.trim().split("\\.");
        if (segs.length != 4) return false;
        try {
            int a = Integer.parseInt(segs[0]);
            int b = Integer.parseInt(segs[1]);
            int c = Integer.parseInt(segs[2]);
            int d = Integer.parseInt(segs[3]);
            if (a < 0 || a > 255 || b < 0 || b > 255 || c < 0 || c > 255 || d < 0 || d > 255) return false;
            return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
        } catch (Exception e) {
            return false;
        }
    }

    private static String randomNonce16() {
        byte[] b = new byte[8];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(16);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String hmacHex32(String key, String msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] dig = mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < dig.length; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex16(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < dig.length; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String getLocalLanIp() {
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            if (nics == null) return null;
            for (NetworkInterface nic : Collections.list(nics)) {
                if (!nic.isUp() || nic.isLoopback()) continue;
                String name = nic.getName().toLowerCase(Locale.US);
                if (!name.contains("wlan") && !name.contains("eth") && !name.contains("rndis")) continue;
                for (InetAddress a : Collections.list(nic.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
