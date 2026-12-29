package com.talqaphone.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.util.Linkify;
import android.view.Gravity;
import android.content.DialogInterface;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.TranslateAnimation;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Antigravity Mobile Pro — Pure Apple Obsidian Monochrome UI.
 * Features:
 * - Real-time /ws-pc-agy WebSocket push (<30ms) + Multi-Chat Offline Archive Cache
 * - Photo & Screenshot sending (AGY_SEND_IMG) with attachment preview
 * - Rich Markdown & Fenced Code Cards with 1-tap Copy
 * - Live Activity Banner with pulsing dot & Stop (Esc) control
 * - Quick Action Chips & Redesigned Narrower iOS Conversations Sheet with App Tags & iOS Scrollbar
 */
public class AntigravityChatActivity extends Activity {
    private static final int REQ_PICK_IMG = 4001;
    private static final int MAX_CACHED_CONVS = 8;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExec = Executors.newFixedThreadPool(2);
    private volatile boolean alive = false;

    private String currentConvId = "latest";
    private final List<TalqaHubData.AgyMessage> messages = new ArrayList<>();
    private boolean isThinking = false;
    private String liveStatus = "";
    private String activeModelLabel = "";
    private long contextUsed = 0L;
    private long contextMax = 1000000L;
    private int contextPct = 0;
    private boolean offlineMode = false;
    private String lastSignature = "";

    private byte[] pendingImgBytes = null;
    private String pendingImgName = "";
    private Bitmap pendingImgThumb = null;

    private final Object wsLock = new Object();
    private volatile WsTunnelSocket agyWs = null;
    private volatile boolean agyWsConnected = false;
    private volatile boolean agyWsLoopRunning = false;

    private LinearLayout rootLayout;
    private TextView subTitleTxt;
    private TextView modelPillTxt;
    private LinearLayout liveBanner;
    private View livePulseDot;
    private TextView liveStatusTxt;
    private ListView msgList;
    private LinearLayout attachPreviewBar;
    private ImageView attachThumbView;
    private TextView attachNameTxt;
    private EditText inputEdit;
    private ChatAdapter chatAdapter;

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            if (!alive) return;
            if (!agyWsConnected) {
                loadMessagesAsync(false);
            }
            mainHandler.postDelayed(this, 4000L);
        }
    };

    private TalqaTheme.Palette pal;
    private Dialog activeSheetDialog = null;

    private void safeIo(Runnable r) {
        if (!ioExec.isShutdown()) {
            try { ioExec.execute(r); } catch (Exception ignored) {}
        }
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

    private GradientDrawable makeIosBubble(int color, int rOuterDp, int rTailDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        float o = dp(rOuterDp);
        float tl = dp(rTailDp);
        if (isAr()) {
            gd.setCornerRadii(new float[]{ o, o, o, o, o, o, tl, tl });
        } else {
            gd.setCornerRadii(new float[]{ o, o, o, o, tl, tl, o, o });
        }
        return gd;
    }

    private GradientDrawable makeStrokeCard(String bgHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setStroke(Math.max(1, dp(1)), Color.parseColor(strokeHex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private GradientDrawable makeGlass(String topHex, String botHex, String strokeHex, int radiusDp) {
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{ Color.parseColor(topHex), Color.parseColor(botHex) });
        if (strokeHex != null) gd.setStroke(Math.max(1, dp(1)), Color.parseColor(strokeHex));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private GradientDrawable makeTopSheetCard(String bgHex, int topRadiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        float r = dp(topRadiusDp);
        gd.setCornerRadii(new float[]{ r, r, r, r, 0f, 0f, 0f, 0f });
        return gd;
    }

    private void attachSpringTouch(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.84f).setDuration(90).start();
                } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start();
                }
                return false;
            }
        });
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
        iv.setBackground(withRipple(bg, "#33FFFFFF"));
        iv.setOnClickListener(l);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        return iv;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pal = TalqaTheme.of(this);
        TalqaTheme.applyWindowBars(this, pal);
        TalqaTheme.applyLayoutDirection(this);
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) task.setExcludeFromRecents(false);
            }
        } catch (Exception ignored) {}

        buildUi();
        restoreCachedMessages(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
        startAgyWsLoop();
        if (!agyWsConnected) loadMessagesAsync(false);
        mainHandler.removeCallbacks(pollTask);
        mainHandler.postDelayed(pollTask, 4000L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        alive = false;
        mainHandler.removeCallbacks(pollTask);
        closeAgyWs();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        closeAgyWs();
        if (activeSheetDialog != null) {
            try { activeSheetDialog.dismiss(); } catch (Exception ignored) {}
            activeSheetDialog = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        try { ioExec.shutdownNow(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    private boolean restoreCachedMessages(String targetConvId) {
        try {
            SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            String key = (targetConvId != null && !targetConvId.isEmpty() && !"latest".equals(targetConvId))
                    ? ("agy_cache_conv_" + targetConvId)
                    : "agy_cache_msgs";
            String raw = prefs.getString(key, "");
            if ((raw == null || raw.isEmpty()) && !"agy_cache_msgs".equals(key)) {
                return false;
            }
            if (raw == null || raw.isEmpty()) return false;
            JSONObject j = new JSONObject(raw);
            String cid = j.optString("conversationId", "");
            if (!cid.isEmpty()) currentConvId = cid;
            JSONArray arr = j.optJSONArray("messages");
            if (arr != null && arr.length() > 0) {
                messages.clear();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    TalqaHubData.AgyMessage m = new TalqaHubData.AgyMessage();
                    m.stepId = o.optInt("id", i);
                    m.role = o.optString("role", "assistant");
                    m.text = o.optString("text", "");
                    m.ts = o.optString("ts", "");
                    if (!m.text.isEmpty()) messages.add(m);
                }
                chatAdapter.notifyDataSetChanged();
                if (chatAdapter.getCount() > 0) msgList.setSelection(chatAdapter.getCount() - 1);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void saveCachedMessages(String convId, List<TalqaHubData.AgyMessage> list) {
        try {
            JSONObject root = new JSONObject();
            root.put("conversationId", convId != null ? convId : "");
            JSONArray arr = new JSONArray();
            int start = Math.max(0, list.size() - 35);
            for (int i = start; i < list.size(); i++) {
                TalqaHubData.AgyMessage m = list.get(i);
                JSONObject o = new JSONObject();
                o.put("id", m.stepId);
                o.put("role", m.role);
                o.put("text", m.text);
                o.put("ts", m.ts);
                arr.put(o);
            }
            root.put("messages", arr);
            String serialized = root.toString();
            SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
            SharedPreferences.Editor ed = prefs.edit();
            ed.putString("agy_cache_msgs", serialized);
            if (convId != null && !convId.isEmpty() && !"latest".equals(convId)) {
                ed.putString("agy_cache_conv_" + convId, serialized);
                JSONArray ids = new JSONArray(prefs.getString("agy_cache_conv_ids", "[]"));
                List<String> idList = new ArrayList<>();
                for (int i = 0; i < ids.length(); i++) {
                    String s = ids.optString(i, "");
                    if (!s.isEmpty() && !s.equals(convId)) idList.add(s);
                }
                idList.add(0, convId);
                while (idList.size() > MAX_CACHED_CONVS) {
                    String evicted = idList.remove(idList.size() - 1);
                    ed.remove("agy_cache_conv_" + evicted);
                }
                JSONArray nextIds = new JSONArray();
                for (String s : idList) nextIds.put(s);
                ed.putString("agy_cache_conv_ids", nextIds.toString());
            }
            ed.apply();
        } catch (Exception ignored) {}
    }

    private void saveCachedConversations(List<TalqaHubData.AgyConversation> convs) {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < convs.size() && i < 20; i++) {
                TalqaHubData.AgyConversation c = convs.get(i);
                JSONObject o = new JSONObject();
                o.put("id", c.id);
                o.put("title", c.title);
                o.put("appTag", c.appTag);
                o.put("preview", c.preview);
                o.put("updatedAt", c.updatedAt);
                o.put("active", c.active);
                arr.put(o);
            }
            getSharedPreferences("talqa_phone", MODE_PRIVATE).edit()
                    .putString("agy_cache_convs", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private List<TalqaHubData.AgyConversation> loadCachedConversations() {
        List<TalqaHubData.AgyConversation> out = new ArrayList<>();
        try {
            String raw = getSharedPreferences("talqa_phone", MODE_PRIVATE).getString("agy_cache_convs", "");
            if (raw == null || raw.isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                TalqaHubData.AgyConversation c = new TalqaHubData.AgyConversation();
                c.id = o.optString("id", "");
                c.title = o.optString("title", "");
                c.appTag = o.optString("appTag", "");
                c.preview = o.optString("preview", "");
                c.updatedAt = o.optLong("updatedAt", 0L);
                c.active = o.optBoolean("active", false);
                if (!c.id.isEmpty()) out.add(c);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void closeAgyWs() {
        agyWsConnected = false;
        synchronized (wsLock) {
            WsTunnelSocket s = agyWs;
            agyWs = null;
            if (s != null) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }
    }

    private boolean writeAgyWsJson(String jsonLine) {
        synchronized (wsLock) {
            WsTunnelSocket s = agyWs;
            if (s == null || s.isClosed()) return false;
            try {
                OutputStream os = s.getOutputStream();
                os.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
                return true;
            } catch (Exception e) {
                try { s.close(); } catch (Exception ignored) {}
                agyWs = null;
                agyWsConnected = false;
                return false;
            }
        }
    }

    private void startAgyWsLoop() {
        if (agyWsLoopRunning) return;
        agyWsLoopRunning = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[8192];
                while (alive) {
                    SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String token = prefs.getString("token", "");
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    String base = TalqaLinkManager.getActivePcBaseUrl(AntigravityChatActivity.this);
                    if (base == null || base.isEmpty()) {
                        String host = prefs.getString("pc_host", "").trim();
                        int port = prefs.getInt("pc_port", 8780);
                        if (!host.isEmpty()) base = "http://" + host + ":" + port;
                        else base = prefs.getString("remote_url", "").trim();
                    }
                    if (base == null || base.isEmpty() || token.isEmpty()) {
                        SystemClock.sleep(500);
                        continue;
                    }
                    WsTunnelSocket sock = null;
                    try {
                        URL u = new URL(base);
                        boolean tls = "https".equalsIgnoreCase(u.getProtocol());
                        int port = u.getPort() > 0 ? u.getPort() : (tls ? 443 : 80);
                        sock = WsTunnelSocket.connect(u.getHost(), tls ? edgeIp : "", port, tls, "/ws-pc-agy", token, Build.MODEL, tls ? 4500 : 1500);
                        sock.setTcpNoDelay(true);
                        sock.setSoTimeout(0);
                        synchronized (wsLock) {
                            if (agyWs != null && agyWs != sock) {
                                try { agyWs.close(); } catch (Exception ignored) {}
                            }
                            agyWs = sock;
                            agyWsConnected = true;
                        }
                        if (!"latest".equals(currentConvId) && !currentConvId.isEmpty()) {
                            try {
                                JSONObject sel = new JSONObject();
                                sel.put("type", "select");
                                sel.put("id", currentConvId);
                                writeAgyWsJson(sel.toString());
                            } catch (Exception ignored) {}
                        }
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
                        }, "TalqaAgyWsPing");
                        pingT.setDaemon(true);
                        pingT.start();

                        java.io.BufferedReader br = new java.io.BufferedReader(
                                new java.io.InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                        String ln;
                        while (alive && !sock.isClosed() && (ln = br.readLine()) != null) {
                            ln = ln.trim();
                            if (!ln.isEmpty()) handleWsLine(ln);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        agyWsConnected = false;
                        synchronized (wsLock) {
                            if (agyWs == sock) agyWs = null;
                        }
                        if (sock != null) try { sock.close(); } catch (Exception ignored) {}
                    }
                    if (alive) SystemClock.sleep(900);
                }
                agyWsLoopRunning = false;
            }
        }, "TalqaAgyWs").start();
    }

    private void handleWsLine(String ln) {
        try {
            JSONObject j = new JSONObject(ln);
            String type = j.optString("type", "");
            if ("messages".equals(type)) {
                final String cid = j.optString("conversationId", "");
                final boolean thinking = j.optBoolean("isThinking", false);
                final String status = j.optString("liveStatus", "");
                final String mLabel = j.optString("activeModelLabel", "");
                final long cUsed = j.optLong("contextUsed", 0L);
                final long cMax = j.optLong("contextMax", 1000000L);
                final int cPct = j.optInt("contextPct", 0);
                JSONArray arr = j.optJSONArray("messages");
                final List<TalqaHubData.AgyMessage> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        TalqaHubData.AgyMessage m = new TalqaHubData.AgyMessage();
                        m.stepId = o.optInt("id", i);
                        m.role = o.optString("role", "assistant");
                        m.text = o.optString("text", "");
                        m.ts = o.optString("ts", "");
                        if (!m.text.isEmpty()) list.add(m);
                    }
                }
                applyMessagesUpdate(cid, thinking, status, mLabel, cUsed, cMax, cPct, list, false);
            } else if ("send_ack".equals(type)) {
                final boolean ok = j.optBoolean("ok", false);
                if (!ok) {
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!alive) return;
                            Toast.makeText(AntigravityChatActivity.this,
                                    t("Open Antigravity on PC first", "\u062a\u0623\u0643\u062f \u0625\u0646 Antigravity \u0645\u0641\u062a\u0648\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                    Toast.LENGTH_SHORT).show();
                            subTitleTxt.setText(t("Send failed", "\u0641\u0634\u0644 \u0627\u0644\u0625\u0631\u0633\u0627\u0644"));
                        }
                    });
                }
            }
        } catch (Exception ignored) {}
    }

    private void updateLiveBannerUi() {
        if (liveBanner == null) return;
        if (isThinking) {
            String msg = (liveStatus != null && !liveStatus.isEmpty())
                    ? liveStatus
                    : t("Working on your request...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0639\u0645\u0644 \u0639\u0644\u0649 \u0637\u0644\u0628\u0643...");
            liveStatusTxt.setText(msg);
            if (liveBanner.getVisibility() != View.VISIBLE) {
                liveBanner.setVisibility(View.VISIBLE);
                AlphaAnimation pulse = new AlphaAnimation(1.0f, 0.25f);
                pulse.setDuration(750);
                pulse.setRepeatMode(Animation.REVERSE);
                pulse.setRepeatCount(Animation.INFINITE);
                livePulseDot.startAnimation(pulse);
            }
        } else {
            livePulseDot.clearAnimation();
            liveBanner.setVisibility(View.GONE);
        }
    }

    private void updateModelPillUi() {
        if (modelPillTxt == null) return;
        String lbl = (activeModelLabel != null && !activeModelLabel.isEmpty())
                ? activeModelLabel
                : t("Model", "\u0627\u0644\u0645\u0648\u062f\u064a\u0644");
        if (lbl.length() > 18) lbl = lbl.replace("Gemini 4 ", "").trim();
        String txt = lbl + (contextPct > 0 ? (" \u00b7 " + contextPct + "%") : "") + " \u25be";
        modelPillTxt.setText(txt);
    }

    private void applyMessagesUpdate(final String cid, final boolean thinking, final String status,
                                     final String mLabel, final long cUsed, final long cMax, final int cPct,
                                     final List<TalqaHubData.AgyMessage> list, final boolean forceScroll) {
        StringBuilder sigB = new StringBuilder();
        sigB.append(cid).append("|").append(thinking).append("|").append(status != null ? status : "")
                .append("|").append(mLabel != null ? mLabel : "").append("|").append(cPct).append("|").append(list.size());
        if (!list.isEmpty()) {
            TalqaHubData.AgyMessage last = list.get(list.size() - 1);
            sigB.append("|").append(last.stepId).append("|").append(last.text.length());
        }
        final String sig = sigB.toString();
        saveCachedMessages(cid, list);
        mainHandler.post(new Runnable() {
            @Override public void run() {
                if (!alive) return;
                offlineMode = false;
                if (mLabel != null && !mLabel.isEmpty()) activeModelLabel = mLabel;
                if (cUsed > 0) {
                    contextUsed = cUsed;
                    contextMax = cMax > 0 ? cMax : 1000000L;
                    contextPct = cPct;
                }
                updateModelPillUi();
                if (!forceScroll && sig.equals(lastSignature)) return;
                lastSignature = sig;
                if (cid != null && !cid.isEmpty()) currentConvId = cid;
                isThinking = thinking;
                liveStatus = status != null ? status : "";
                subTitleTxt.setText(isThinking
                        ? t("Antigravity is working...", "Antigravity \u064a\u0639\u0645\u0644 \u0627\u0644\u0622\u0646...")
                        : t("Live · Instant", "\u0645\u062a\u0635\u0644 \u00b7 \u0641\u0648\u0631\u064a"));
                updateLiveBannerUi();
                messages.clear();
                messages.addAll(list);
                chatAdapter.notifyDataSetChanged();
                if (chatAdapter.getCount() > 0) {
                    msgList.setSelection(chatAdapter.getCount() - 1);
                }
            }
        });
    }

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

        // Balanced 3-Part iOS Top Navigation Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(14), dp(8), dp(14), dp(8));
        top.setBackgroundColor(pal.bg);

        ImageView backBtn = makeIconBtn("back", 36, 17, "#FFFFFF", "#1C1D22", "#18FFFFFF", new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(backBtn);

        FrameLayout centerWrap = new FrameLayout(this);
        LinearLayout centerPill = new LinearLayout(this);
        centerPill.setOrientation(LinearLayout.VERTICAL);
        centerPill.setGravity(Gravity.CENTER);
        centerPill.setPadding(dp(16), dp(6), dp(16), dp(6));
        centerPill.setBackground(withRipple(makeGlass("#1C1E24", "#15171C", "#24FFFFFF", 99), "#33FFFFFF"));
        centerPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showIosModelQuotaSheet(); }
        });

        TextView titleTxt = new TextView(this);
        titleTxt.setText("Antigravity");
        titleTxt.setTextColor(Color.parseColor("#FFFFFF"));
        titleTxt.setTextSize(13.5f);
        titleTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        if (Build.VERSION.SDK_INT >= 21) titleTxt.setLetterSpacing(-0.01f);
        titleTxt.setGravity(Gravity.CENTER);
        titleTxt.setSingleLine(true);
        centerPill.addView(titleTxt);

        modelPillTxt = new TextView(this);
        modelPillTxt.setText(t("Model", "\u0627\u0644\u0645\u0648\u062f\u064a\u0644") + " \u25be");
        modelPillTxt.setTextColor(Color.parseColor("#8E8E93"));
        modelPillTxt.setTextSize(10.5f);
        modelPillTxt.setGravity(Gravity.CENTER);
        modelPillTxt.setSingleLine(true);
        centerPill.addView(modelPillTxt);

        subTitleTxt = new TextView(this);
        subTitleTxt.setTextColor(pal.muted);
        subTitleTxt.setTextSize(9.5f);
        subTitleTxt.setGravity(Gravity.CENTER);
        subTitleTxt.setSingleLine(true);
        subTitleTxt.setText(t("Live · Instant", "\u0645\u062a\u0635\u0644 \u00b7 \u0641\u0648\u0631\u064a"));
        centerPill.addView(subTitleTxt);

        FrameLayout.LayoutParams cplp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        centerWrap.addView(centerPill, cplp);
        top.addView(centerWrap, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView convsBtn = makeIconBtn("list", 36, 17, "#ECECEF", "#1C1D22", "#18FFFFFF", new View.OnClickListener() {
            @Override public void onClick(View v) { showConversationsPicker(); }
        });
        ((LinearLayout.LayoutParams) convsBtn.getLayoutParams()).setMarginEnd(dp(8));
        top.addView(convsBtn);

        ImageView scrBtn = makeIconBtn("display", 36, 17, "#ECECEF", "#1C1D22", "#18FFFFFF", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(AntigravityChatActivity.this, RemotePcActivity.class));
            }
        });
        top.addView(scrBtn);

        rootLayout.addView(top);

        // iOS Dynamic Island Live Activity Capsule
        liveBanner = new LinearLayout(this);
        liveBanner.setOrientation(LinearLayout.HORIZONTAL);
        liveBanner.setGravity(Gravity.CENTER_VERTICAL);
        liveBanner.setPadding(dp(14), dp(8), dp(10), dp(8));
        liveBanner.setBackground(makeGlass("#1A1C22", "#13151A", "#22FFFFFF", 99));
        liveBanner.setVisibility(View.GONE);

        livePulseDot = new View(this);
        livePulseDot.setBackground(makeCard("#FFFFFF", 99));
        LinearLayout.LayoutParams pdlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        pdlp.setMarginEnd(dp(9));
        liveBanner.addView(livePulseDot, pdlp);

        liveStatusTxt = new TextView(this);
        liveStatusTxt.setText(t("Working on your request...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0639\u0645\u0644 \u0639\u0644\u0649 \u0637\u0644\u0628\u0643..."));
        liveStatusTxt.setTextColor(Color.parseColor("#ECECEF"));
        liveStatusTxt.setTextSize(12.5f);
        liveStatusTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        liveStatusTxt.setSingleLine(true);
        liveStatusTxt.setEllipsize(TextUtils.TruncateAt.END);
        liveBanner.addView(liveStatusTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout stopBtn = new LinearLayout(this);
        stopBtn.setOrientation(LinearLayout.HORIZONTAL);
        stopBtn.setGravity(Gravity.CENTER_VERTICAL);
        stopBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        stopBtn.setBackground(withRipple(makeCard("#26E50914", 99), "#33E50914"));
        ImageView stopIc = new ImageView(this);
        stopIc.setImageDrawable(sfIcon("stop", 11, "#FF1F26"));
        LinearLayout.LayoutParams sicLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        sicLp.setMarginEnd(dp(5));
        stopBtn.addView(stopIc, sicLp);
        TextView stopTxt = new TextView(this);
        stopTxt.setText(t("Stop", "\u0625\u064a\u0642\u0627\u0641"));
        stopTxt.setTextColor(Color.parseColor("#FF1F26"));
        stopTxt.setTextSize(11f);
        stopTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        stopBtn.addView(stopTxt);
        stopBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendStopAction(); }
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.setMarginStart(dp(8));
        liveBanner.addView(stopBtn, sblp);

        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblp.setMargins(dp(16), dp(2), dp(16), dp(4));
        rootLayout.addView(liveBanner, lblp);

        // Chat Messages List (Authentic Apple iOS Stream on Pure OLED #000000)
        msgList = new ListView(this);
        msgList.setDivider(null);
        msgList.setDividerHeight(dp(16));
        msgList.setPadding(dp(16), dp(10), dp(16), dp(14));
        msgList.setClipToPadding(false);
        msgList.setVerticalScrollBarEnabled(true);
        msgList.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        msgList.setScrollbarFadingEnabled(true);
        if (Build.VERSION.SDK_INT >= 16) msgList.setScrollBarSize(dp(3));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable thumb = makeCard("#40FFFFFF", 99);
            thumb.setSize(dp(3), dp(36));
            msgList.setVerticalScrollbarThumbDrawable(thumb);
        }
        msgList.setStackFromBottom(true);
        msgList.setTranscriptMode(ListView.TRANSCRIPT_MODE_NORMAL);
        chatAdapter = new ChatAdapter();
        msgList.setAdapter(chatAdapter);
        rootLayout.addView(msgList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Attachment Preview Bar (shown when an image is picked)
        attachPreviewBar = new LinearLayout(this);
        attachPreviewBar.setOrientation(LinearLayout.HORIZONTAL);
        attachPreviewBar.setGravity(Gravity.CENTER_VERTICAL);
        attachPreviewBar.setPadding(dp(14), dp(6), dp(14), dp(4));
        attachPreviewBar.setBackgroundColor(Color.parseColor("#000000"));
        attachPreviewBar.setVisibility(View.GONE);

        LinearLayout attachCard = new LinearLayout(this);
        attachCard.setOrientation(LinearLayout.HORIZONTAL);
        attachCard.setGravity(Gravity.CENTER_VERTICAL);
        attachCard.setPadding(dp(8), dp(6), dp(8), dp(6));
        attachCard.setBackground(makeCard("#18191E", 18));

        attachThumbView = new ImageView(this);
        attachThumbView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        attachThumbView.setBackground(makeCard("#0A0C12", 10));
        if (Build.VERSION.SDK_INT >= 21) attachThumbView.setClipToOutline(true);
        LinearLayout.LayoutParams atlp = new LinearLayout.LayoutParams(dp(40), dp(40));
        atlp.setMarginEnd(dp(10));
        attachCard.addView(attachThumbView, atlp);

        attachNameTxt = new TextView(this);
        attachNameTxt.setTextColor(Color.parseColor("#ECECEF"));
        attachNameTxt.setTextSize(12.5f);
        attachNameTxt.setSingleLine(true);
        attachNameTxt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        attachCard.addView(attachNameTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView clearAttachBtn = makeIconBtn("close", 28, 13, "#ECECEF", "#26272B", null, new View.OnClickListener() {
            @Override public void onClick(View v) { clearPendingImage(); }
        });
        ((LinearLayout.LayoutParams) clearAttachBtn.getLayoutParams()).setMarginStart(dp(8));
        attachCard.addView(clearAttachBtn);

        attachPreviewBar.addView(attachCard, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootLayout.addView(attachPreviewBar);

        // Floating iOS Liquid-Glass Composer Capsule
        LinearLayout composerWrap = new LinearLayout(this);
        composerWrap.setOrientation(LinearLayout.HORIZONTAL);
        composerWrap.setGravity(Gravity.BOTTOM);
        composerWrap.setPadding(dp(12), dp(6), dp(12), dp(12));
        composerWrap.setBackgroundColor(Color.parseColor("#000000"));

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(6), dp(5), dp(6), dp(5));
        pill.setBackground(makeGlass("#1C1D22", "#15161B", "#26FFFFFF", 28));
        if (Build.VERSION.SDK_INT >= 21) pill.setElevation(dp(6));

        ImageView imgBtn = makeIconBtn("image", 34, 17, "#ECECEF", "#26272B", null, new View.OnClickListener() {
            @Override public void onClick(View v) { pickImageForChat(); }
        });
        ((LinearLayout.LayoutParams) imgBtn.getLayoutParams()).setMarginEnd(dp(8));
        pill.addView(imgBtn);

        inputEdit = new EditText(this);
        inputEdit.setHint(t("Ask Antigravity...", "\u0627\u0633\u0623\u0644 Antigravity..."));
        inputEdit.setHintTextColor(Color.parseColor("#6E6E73"));
        inputEdit.setTextColor(Color.parseColor("#FFFFFF"));
        inputEdit.setTextSize(15f);
        inputEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        inputEdit.setSingleLine(false);
        inputEdit.setMaxLines(4);
        inputEdit.setHorizontallyScrolling(false);
        inputEdit.setImeOptions(EditorInfo.IME_ACTION_SEND);
        inputEdit.setBackgroundColor(Color.TRANSPARENT);
        inputEdit.setPadding(dp(2), dp(7), dp(8), dp(7));
        inputEdit.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                    sendCurrentPrompt();
                    return true;
                }
                return false;
            }
        });
        inputEdit.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event != null && event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER && !event.isShiftPressed()) {
                    sendCurrentPrompt();
                    return true;
                }
                return false;
            }
        });
        pill.addView(inputEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView sendBtn = new ImageView(this);
        sendBtn.setImageDrawable(TalqaTheme.icon(this, "arrow_up", 17, pal.accentInk));
        sendBtn.setScaleType(ImageView.ScaleType.CENTER);
        sendBtn.setBackground(TalqaTheme.ripple(TalqaTheme.card(this, pal.accentBg, 99), pal.rippleOnAccent));
        sendBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendCurrentPrompt(); }
        });
        sendBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        attachSpringTouch(sendBtn);
        pill.addView(sendBtn);

        composerWrap.addView(pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootLayout.addView(composerWrap);

        setContentView(rootLayout);
    }

    private void pickImageForChat() {
        try {
            Intent it = new Intent(Intent.ACTION_GET_CONTENT);
            it.setType("image/*");
            it.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(it, t("Select Image", "\u0627\u062e\u062a\u0631 \u0635\u0648\u0631\u0629")), REQ_PICK_IMG);
        } catch (Exception e) {
            Toast.makeText(this, t("Cannot open gallery", "\u062a\u0639\u0630\u0631 \u0641\u062a\u062d \u0627\u0644\u0645\u0639\u0631\u0636"), Toast.LENGTH_SHORT).show();
        }
    }

    private void clearPendingImage() {
        pendingImgBytes = null;
        pendingImgName = "";
        if (attachThumbView != null) attachThumbView.setImageBitmap(null);
        if (pendingImgThumb != null) {
            try { pendingImgThumb.recycle(); } catch (Exception ignored) {}
            pendingImgThumb = null;
        }
        if (attachPreviewBar != null) attachPreviewBar.setVisibility(View.GONE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMG && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            ioExec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        InputStream is = getContentResolver().openInputStream(uri);
                        if (is == null) return;
                        byte[] raw = TalqaHubData.readStreamBytes(is);
                        is.close();
                        if (raw.length < 100) return;

                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
                        int maxDim = Math.max(opts.outWidth, opts.outHeight);
                        byte[] finalBytes = raw;
                        int sample = 1;
                        while (maxDim / sample > 1600) sample *= 2;
                        BitmapFactory.Options dOpts = new BitmapFactory.Options();
                        dOpts.inSampleSize = sample;
                        Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, dOpts);
                        if (bmp != null) {
                            if (maxDim > 1600 || raw.length > 1800 * 1024) {
                                int w = bmp.getWidth(), h = bmp.getHeight();
                                if (Math.max(w, h) > 1600) {
                                    float sc = 1600f / Math.max(w, h);
                                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * sc)), Math.max(1, Math.round(h * sc)), true);
                                    if (scaled != bmp) { bmp.recycle(); bmp = scaled; }
                                }
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                bmp.compress(Bitmap.CompressFormat.JPEG, 86, baos);
                                finalBytes = baos.toByteArray();
                            }
                            final Bitmap thumb = Bitmap.createScaledBitmap(bmp, 88, 88, true);
                            bmp.recycle();
                            final byte[] readyBytes = finalBytes;
                            final String fName = "photo_" + System.currentTimeMillis() + ".jpg";
                            mainHandler.post(new Runnable() {
                                @Override public void run() {
                                    if (!alive) return;
                                    pendingImgBytes = readyBytes;
                                    pendingImgName = fName;
                                    if (pendingImgThumb != null) try { pendingImgThumb.recycle(); } catch (Exception ignored) {}
                                    pendingImgThumb = thumb;
                                    attachThumbView.setImageBitmap(thumb);
                                    attachNameTxt.setText(t("Photo ready", "\u0635\u0648\u0631\u0629 \u062c\u0627\u0647\u0632\u0629") + " \u00b7 " + Math.max(1, readyBytes.length / 1024) + " KB");
                                    attachPreviewBar.setVisibility(View.VISIBLE);
                                }
                            });
                        }
                    } catch (Exception ignored) {}
                }
            });
        }
    }

    private void loadMessagesAsync(final boolean forceScroll) {
        final String cid = currentConvId;
        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.AgyMessagesResult res = TalqaHubData.fetchAgyMessages(AntigravityChatActivity.this, cid, 50);
                if (!res.ok) {
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!alive || agyWsConnected) return;
                            offlineMode = true;
                            subTitleTxt.setText(t("Offline · Saved History", "\u0623\u0648\u0641\u0644\u0627\u064a\u0646 \u00b7 \u0633\u062c\u0644 \u0645\u062d\u0641\u0648\u0638"));
                            if (modelPillTxt != null) modelPillTxt.setText(t("Offline · History", "\u0623\u0648\u0641\u0644\u0627\u064a\u0646 \u00b7 \u0645\u062d\u0641\u0648\u0638"));
                        }
                    });
                    return;
                }
                applyMessagesUpdate(res.conversationId, res.isThinking, res.liveStatus,
                        res.activeModelLabel, res.contextUsed, res.contextMax, res.contextPct,
                        res.messages, forceScroll);
            }
        });
    }

    private void sendStopAction() {
        Toast.makeText(this, t("Stopping...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u064a\u0642\u0627\u0641..."), Toast.LENGTH_SHORT).show();
        ioExec.execute(new Runnable() {
            @Override public void run() {
                boolean sentViaWs = false;
                try {
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "action");
                    pkt.put("action", "stop");
                    sentViaWs = writeAgyWsJson(pkt.toString());
                } catch (Exception ignored) {}
                if (!sentViaWs) {
                    TalqaHubData.sendAgyAction(AntigravityChatActivity.this, "stop");
                }
            }
        });
    }

    private void sendCurrentPrompt() {
        final String txt = inputEdit.getText() != null ? inputEdit.getText().toString().trim() : "";
        if (pendingImgBytes != null) {
            final byte[] img = pendingImgBytes;
            final String imgName = pendingImgName;
            inputEdit.setText("");
            clearPendingImage();

            TalqaHubData.AgyMessage opt = new TalqaHubData.AgyMessage();
            opt.role = "user";
            opt.text = txt.isEmpty() ? "[Photo]" : ("[Photo] " + txt);
            messages.add(opt);
            isThinking = true;
            liveStatus = t("Sending photo...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 \u0627\u0644\u0635\u0648\u0631\u0629...");
            subTitleTxt.setText(t("Sending photo...", "\u062c\u0627\u0631\u064a \u0625\u0631\u0633\u0627\u0644 \u0627\u0644\u0635\u0648\u0631\u0629..."));
            updateLiveBannerUi();
            chatAdapter.notifyDataSetChanged();
            msgList.setSelection(Math.max(0, chatAdapter.getCount() - 1));

            safeIo(new Runnable() {
                @Override public void run() {
                    final boolean ok = TalqaHubData.sendAgyImage(AntigravityChatActivity.this, img, imgName, txt);
                    mainHandler.post(new Runnable() {
                        @Override public void run() {
                            if (!alive) return;
                            if (!ok) {
                                isThinking = false;
                                updateLiveBannerUi();
                                chatAdapter.notifyDataSetChanged();
                                Toast.makeText(AntigravityChatActivity.this,
                                        t("Open Antigravity on PC first", "\u062a\u0623\u0643\u062f \u0625\u0646 Antigravity \u0645\u0641\u062a\u0648\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                        Toast.LENGTH_SHORT).show();
                                subTitleTxt.setText(t("Send failed", "\u0641\u0634\u0644 \u0627\u0644\u0625\u0631\u0633\u0627\u0644"));
                            } else {
                                subTitleTxt.setText(t("Antigravity is working...", "Antigravity \u064a\u0639\u0645\u0644 \u0627\u0644\u0622\u0646..."));
                                lastSignature = "";
                                mainHandler.postDelayed(new Runnable() {
                                    @Override public void run() { if (alive) loadMessagesAsync(true); }
                                }, 550L);
                            }
                        }
                    });
                }
            });
            return;
        }

        if (txt.isEmpty()) return;
        inputEdit.setText("");
        sendPromptText(txt);
    }

    private void sendPromptText(final String txt) {
        if (txt == null || txt.trim().isEmpty()) return;
        final String clean = txt.trim();

        TalqaHubData.AgyMessage opt = new TalqaHubData.AgyMessage();
        opt.role = "user";
        opt.text = clean;
        messages.add(opt);
        isThinking = true;
        liveStatus = t("Sending...", "\u062c\u0627\u0631\u064a \u0627\u0644\u0625\u0631\u0633\u0627\u0644...");
        subTitleTxt.setText(liveStatus);
        updateLiveBannerUi();
        chatAdapter.notifyDataSetChanged();
        msgList.setSelection(Math.max(0, chatAdapter.getCount() - 1));

        safeIo(new Runnable() {
            @Override public void run() {
                boolean sentViaWs = false;
                try {
                    JSONObject pkt = new JSONObject();
                    pkt.put("type", "send");
                    pkt.put("text", clean);
                    sentViaWs = writeAgyWsJson(pkt.toString());
                } catch (Exception ignored) {}
                if (sentViaWs) return;

                final boolean ok = TalqaHubData.sendAgyMessage(AntigravityChatActivity.this, clean);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!alive) return;
                        if (!ok) {
                            isThinking = false;
                            updateLiveBannerUi();
                            chatAdapter.notifyDataSetChanged();
                            Toast.makeText(AntigravityChatActivity.this,
                                    t("Open Antigravity on PC first", "\u062a\u0623\u0643\u062f \u0625\u0646 Antigravity \u0645\u0641\u062a\u0648\u062d \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"),
                                    Toast.LENGTH_SHORT).show();
                            subTitleTxt.setText(t("Send failed", "\u0641\u0634\u0644 \u0627\u0644\u0625\u0631\u0633\u0627\u0644"));
                        } else {
                            subTitleTxt.setText(t("Antigravity is working...", "Antigravity \u064a\u0639\u0645\u0644 \u0627\u0644\u0622\u0646..."));
                            lastSignature = "";
                            mainHandler.postDelayed(new Runnable() {
                                @Override public void run() { if (alive) loadMessagesAsync(true); }
                            }, 500L);
                        }
                    }
                });
            }
        });
    }

    private String formatRelTime(long ms) {
        if (ms <= 0L) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - ms);
        if (diff < 120_000L) return t("Now", "\u0627\u0644\u0622\u0646");
        long mins = diff / 60_000L;
        if (mins < 60L) return mins + "m";
        long hrs = mins / 60L;
        if (hrs < 24L) return hrs + "h";
        try {
            return new SimpleDateFormat("dd MMM", Locale.US).format(new Date(ms));
        } catch (Exception e) {
            return "";
        }
    }

    private void copyText(String txt) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Antigravity", txt));
                Toast.makeText(this, t("Copied \u2713", "\u062a\u0645 \u0627\u0644\u0646\u0633\u062e \u2713"), Toast.LENGTH_SHORT).show();
            }
        } catch (Exception ignored) {}
    }

    private String formatTokensShort(long tok) {
        if (tok >= 1_000_000L) return String.format(Locale.US, "%.1fM", tok / 1_000_000f);
        if (tok >= 1_000L) return Math.round(tok / 1_000f) + "K";
        return String.valueOf(tok);
    }

    private void showIosModelQuotaSheet() {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#80000000"));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(makeTopSheetCard("#1C1C1E", 28));
        sheet.setPadding(dp(16), dp(10), dp(16), dp(22));
        sheet.setClickable(true);

        View handle = new View(this);
        handle.setBackground(makeCard("#48484A", 99));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        sheet.addView(handle, hlp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(2), 0, 0, dp(10));

        TextView hTitle = new TextView(this);
        hTitle.setText(t("Model & Usage", "\u0627\u0644\u0645\u0648\u062f\u064a\u0644 \u0648\u0627\u0644\u0627\u0633\u062a\u0647\u0644\u0627\u0643"));
        hTitle.setTextColor(Color.parseColor("#F4F4F5"));
        hTitle.setTextSize(16f);
        hTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        head.addView(hTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TalqaHubData.AgyModelPopupResult[] curPopup = new TalqaHubData.AgyModelPopupResult[1];
        final ImageView popupImg = new ImageView(this);
        final TextView statusHint = new TextView(this);

        ImageView refBtn = makeIconBtn("refresh", 28, 13, "#E4E4E7", "#1F2433", "#24FFFFFF", new View.OnClickListener() {
            @Override public void onClick(View v) {
                statusHint.setText(t("Refreshing...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u062d\u062f\u064a\u062b..."));
                ioExec.execute(new Runnable() {
                    @Override public void run() {
                        final TalqaHubData.AgyModelPopupResult res = TalqaHubData.fetchAgyModelPopup(AntigravityChatActivity.this);
                        mainHandler.post(new Runnable() {
                            @Override public void run() {
                                if (!dlg.isShowing()) return;
                                if (res.ok && res.image != null) {
                                    curPopup[0] = res;
                                    popupImg.setImageBitmap(res.image);
                                    statusHint.setText(t("Tap any model or View Usage below", "\u0627\u0636\u063a\u0637 \u0639\u0644\u0649 \u0623\u064a \u0645\u0648\u062f\u064a\u0644 \u0623\u0648 \u0639\u0631\u0636 \u0627\u0644\u0627\u0633\u062a\u0647\u0644\u0627\u0643 \u0644\u062a\u063a\u064a\u064a\u0631\u0647 \u0641\u0648\u0631\u0627\u064b"));
                                } else {
                                    statusHint.setText(t("Open Antigravity on PC first", "\u0627\u0641\u062a\u062d Antigravity \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0623\u0648\u0644\u0627\u064b"));
                                }
                            }
                        });
                    }
                });
            }
        });
        ((LinearLayout.LayoutParams) refBtn.getLayoutParams()).setMarginEnd(dp(8));
        head.addView(refBtn);

        ImageView closeBtn = makeIconBtn("close", 28, 13, "#E4E4E7", "#1F2433", "#24FFFFFF", new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        head.addView(closeBtn);
        sheet.addView(head);

        // Context Window Card
        LinearLayout ctxCard = new LinearLayout(this);
        ctxCard.setOrientation(LinearLayout.VERTICAL);
        ctxCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        ctxCard.setBackground(makeCard("#2C2C2E", 16));

        LinearLayout ctxTop = new LinearLayout(this);
        ctxTop.setOrientation(LinearLayout.HORIZONTAL);
        ctxTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout ctxLeft = new LinearLayout(this);
        ctxLeft.setOrientation(LinearLayout.VERTICAL);
        TextView mNameTv = new TextView(this);
        mNameTv.setText(!activeModelLabel.isEmpty() ? activeModelLabel : t("Active Model", "\u0627\u0644\u0645\u0648\u062f\u064a\u0644 \u0627\u0644\u062d\u0627\u0644\u064a"));
        mNameTv.setTextColor(Color.parseColor("#F4F4F5"));
        mNameTv.setTextSize(13.5f);
        mNameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        ctxLeft.addView(mNameTv);

        TextView ctxStatTv = new TextView(this);
        String ctxLine = t("Context: ", "\u0627\u0644\u0633\u064a\u0627\u0642: ") + contextPct + "% \u00b7 "
                + formatTokensShort(contextUsed) + " / " + formatTokensShort(contextMax);
        ctxStatTv.setText(ctxLine);
        ctxStatTv.setTextColor(Color.parseColor("#8E95A5"));
        ctxStatTv.setTextSize(11f);
        ctxLeft.addView(ctxStatTv);
        ctxTop.addView(ctxLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView compactBtn = new TextView(this);
        compactBtn.setText("/compact");
        compactBtn.setTextColor(Color.parseColor("#F4F4F5"));
        compactBtn.setTextSize(11f);
        compactBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        compactBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        compactBtn.setBackground(withRipple(makeCard("#1D2231", 99), "#33FFFFFF"));
        compactBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                sendPromptText("/compact");
            }
        });
        ctxTop.addView(compactBtn);
        ctxCard.addView(ctxTop);

        final FrameLayout barTrack = new FrameLayout(this);
        barTrack.setBackground(TalqaTheme.card(this, pal.surface2, 99));
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        btlp.topMargin = dp(8);
        final View barFill = new View(this);
        barFill.setBackground(TalqaTheme.card(this, pal.accentBg, 99));
        final int pctClamped = Math.max(4, Math.min(100, contextPct));
        barTrack.addView(barFill, new FrameLayout.LayoutParams(dp(12), dp(5)));
        barTrack.post(new Runnable() {
            @Override public void run() {
                int w = barTrack.getWidth();
                if (w > 0) barFill.setLayoutParams(new FrameLayout.LayoutParams(Math.max(dp(8), Math.round(w * (pctClamped / 100f))), dp(5)));
            }
        });
        ctxCard.addView(barTrack, btlp);

        LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cclp.bottomMargin = dp(10);
        sheet.addView(ctxCard, cclp);

        // Live Antigravity Popover Section
        statusHint.setText(t("Loading Antigravity models & quota...", "\u062c\u0627\u0631\u064a \u062a\u062d\u0645\u064a\u0644 \u0627\u0644\u0645\u0648\u062f\u064a\u0644\u0627\u062a \u0648\u0646\u0633\u0628\u0629 \u0627\u0644\u0627\u0633\u062a\u0647\u0644\u0627\u0643..."));
        statusHint.setTextColor(Color.parseColor("#8E95A5"));
        statusHint.setTextSize(11f);
        statusHint.setPadding(dp(2), 0, dp(2), dp(6));
        sheet.addView(statusHint);

        FrameLayout imgFrame = new FrameLayout(this);
        imgFrame.setBackground(makeCard("#0E1017", 16));
        if (Build.VERSION.SDK_INT >= 21) imgFrame.setClipToOutline(true);
        popupImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        popupImg.setAdjustViewBounds(true);
        imgFrame.addView(popupImg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int maxImgH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.46f);
        sheet.addView(imgFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxImgH));

        final float[] downXY = new float[2];
        popupImg.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                TalqaHubData.AgyModelPopupResult p = curPopup[0];
                if (p == null || !p.ok || v.getWidth() <= 0 || v.getHeight() <= 0) return false;
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    downXY[0] = ev.getX();
                    downXY[1] = ev.getY();
                    return true;
                }
                if (ev.getAction() == MotionEvent.ACTION_UP) {
                    float dx = ev.getX() - downXY[0];
                    float dy = ev.getY() - downXY[1];
                    float imgL = 0f, imgT = 0f, imgW = v.getWidth(), imgH = v.getHeight();
                    Drawable drw = popupImg.getDrawable();
                    if (drw != null && drw.getIntrinsicWidth() > 0 && drw.getIntrinsicHeight() > 0) {
                        float scale = Math.min(imgW / drw.getIntrinsicWidth(), imgH / drw.getIntrinsicHeight());
                        float rw = drw.getIntrinsicWidth() * scale;
                        float rh = drw.getIntrinsicHeight() * scale;
                        imgL = (imgW - rw) * 0.5f;
                        imgT = (imgH - rh) * 0.5f;
                        imgW = rw;
                        imgH = rh;
                    }
                    int sx = p.x + Math.round(Math.max(0f, Math.min(1f, (ev.getX() - imgL) / Math.max(1f, imgW))) * p.w);
                    int sy = p.y + Math.round(Math.max(0f, Math.min(1f, (ev.getY() - imgT) / Math.max(1f, imgH))) * p.h);
                    if (Math.abs(dy) > dp(24) && Math.abs(dy) > Math.abs(dx)) {
                        final int delta = dy > 0 ? 180 : -180;
                        final int fx = sx, fy = sy;
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                final TalqaHubData.AgyModelPopupResult res = TalqaHubData.scrollAgyModelPopup(AntigravityChatActivity.this, fx, fy, delta);
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (dlg.isShowing() && res.ok && res.image != null) {
                                            curPopup[0] = res;
                                            popupImg.setImageBitmap(res.image);
                                        }
                                    }
                                });
                            }
                        });
                    } else {
                        final int fx = sx, fy = sy;
                        statusHint.setText(t("Applying...", "\u062c\u0627\u0631\u064a \u0627\u0644\u062a\u0637\u0628\u064a\u0642..."));
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                final TalqaHubData.AgyModelPopupResult res = TalqaHubData.tapAgyModelPopup(AntigravityChatActivity.this, fx, fy);
                                mainHandler.post(new Runnable() {
                                    @Override public void run() {
                                        if (!dlg.isShowing()) return;
                                        if (res.ok && res.image != null) {
                                            curPopup[0] = res;
                                            popupImg.setImageBitmap(res.image);
                                        }
                                        statusHint.setText(t("Updated \u2713", "\u062a\u0645 \u0627\u0644\u062a\u062d\u062f\u064a\u062b \u2713"));
                                    }
                                });
                            }
                        });
                    }
                    return true;
                }
                return false;
            }
        });

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.bottomMargin = 0;
        scrim.addView(sheet, slp);

        AlphaAnimation fadeIn = new AlphaAnimation(0f, 1f);
        fadeIn.setDuration(180);
        scrim.startAnimation(fadeIn);
        TranslateAnimation slideUp = new TranslateAnimation(
                Animation.RELATIVE_TO_SELF, 0f, Animation.RELATIVE_TO_SELF, 0f,
                Animation.RELATIVE_TO_SELF, 0.25f, Animation.RELATIVE_TO_SELF, 0f);
        slideUp.setDuration(240);
        slideUp.setInterpolator(new DecelerateInterpolator(2.2f));
        sheet.startAnimation(slideUp);

        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                ioExec.execute(new Runnable() {
                    @Override public void run() { TalqaHubData.closeAgyModelPopup(AntigravityChatActivity.this); }
                });
            }
        });

        dlg.setContentView(scrim);
        dlg.show();

        ioExec.execute(new Runnable() {
            @Override public void run() {
                final TalqaHubData.AgyModelPopupResult res = TalqaHubData.fetchAgyModelPopup(AntigravityChatActivity.this);
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!dlg.isShowing()) return;
                        if (res.ok && res.image != null) {
                            curPopup[0] = res;
                            popupImg.setImageBitmap(res.image);
                            statusHint.setText(t("Tap any model or View Usage below", "\u0627\u0636\u063a\u0637 \u0639\u0644\u0649 \u0623\u064a \u0645\u0648\u062f\u064a\u0644 \u0623\u0648 \u0639\u0631\u0636 \u0627\u0644\u0627\u0633\u062a\u0647\u0644\u0627\u0643 \u0644\u062a\u063a\u064a\u064a\u0631\u0647 \u0641\u0648\u0631\u0627\u064b"));
                        } else {
                            statusHint.setText(t("Open Antigravity on PC first", "\u0627\u0641\u062a\u062d Antigravity \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631 \u0623\u0648\u0644\u0627\u064b"));
                        }
                    }
                });
            }
        });
    }

    private void showConversationsPicker() {
        ioExec.execute(new Runnable() {
            @Override public void run() {
                List<TalqaHubData.AgyConversation> convs = TalqaHubData.fetchAgyConversations(AntigravityChatActivity.this);
                final boolean isOfflineList;
                if (!convs.isEmpty()) {
                    saveCachedConversations(convs);
                    isOfflineList = false;
                } else {
                    convs = loadCachedConversations();
                    isOfflineList = true;
                }
                final List<TalqaHubData.AgyConversation> finalList = convs;
                mainHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!alive) return;
                        if (finalList.isEmpty()) {
                            Toast.makeText(AntigravityChatActivity.this, t("No conversations found", "\u0644\u0627 \u062a\u0648\u062c\u062f \u0645\u062d\u0627\u062f\u062b\u0627\u062a"), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showIosChatsSheet(finalList, isOfflineList);
                    }
                });
            }
        });
    }

    private void showIosChatsSheet(final List<TalqaHubData.AgyConversation> convs, final boolean isOfflineList) {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.parseColor("#80000000"));
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(makeTopSheetCard("#1C1C1E", 28));
        sheet.setPadding(dp(16), dp(10), dp(16), dp(18));
        sheet.setClickable(true);

        // Top iOS 18 Grabber Pill
        View handle = new View(this);
        handle.setBackground(makeCard("#48484A", 99));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(36), dp(5));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(12);
        sheet.addView(handle, hlp);

        // Apple iOS Sheet Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), 0, dp(2), dp(12));

        TextView hTitle = new TextView(this);
        hTitle.setText(t("Conversations", "\u0627\u0644\u0645\u062d\u0627\u062f\u062b\u0627\u062a"));
        hTitle.setTextColor(Color.parseColor("#FFFFFF"));
        hTitle.setTextSize(18f);
        hTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        head.addView(hTitle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView countPill = new TextView(this);
        countPill.setText(String.valueOf(convs.size()));
        countPill.setTextColor(Color.parseColor("#AEAEB2"));
        countPill.setTextSize(11f);
        countPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        countPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        countPill.setBackground(makeCard("#2C2C2E", 99));
        LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cntLp.setMarginStart(dp(8));
        head.addView(countPill, cntLp);

        View headSpacer = new View(this);
        head.addView(headSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        if (isOfflineList) {
            TextView offBadge = new TextView(this);
            offBadge.setText(t("Offline", "\u0623\u0648\u0641\u0644\u0627\u064a\u0646"));
            offBadge.setTextColor(Color.parseColor("#FF9F0A"));
            offBadge.setTextSize(10.5f);
            offBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            offBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
            offBadge.setBackground(makeCard("#2C2314", 99));
            LinearLayout.LayoutParams oblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            oblp.setMarginEnd(dp(8));
            head.addView(offBadge, oblp);
        }

        ImageView closeBtn = makeIconBtn("close", 30, 13, "#AEAEB2", "#2C2C2E", null, new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        attachSpringTouch(closeBtn);
        head.addView(closeBtn);
        sheet.addView(head);

        // Live iOS Search Bar
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(11), dp(7), dp(10), dp(7));
        searchWrap.setBackground(makeCard("#2C2C2E", 12));

        ImageView searchIc = new ImageView(this);
        searchIc.setImageDrawable(sfIcon("search", 15, "#8E8E93"));
        LinearLayout.LayoutParams silp = new LinearLayout.LayoutParams(dp(16), dp(16));
        silp.setMarginEnd(dp(8));
        searchWrap.addView(searchIc, silp);

        final EditText searchEdit = new EditText(this);
        searchEdit.setHint(t("Search conversations", "\u0628\u062d\u062b \u0641\u064a \u0627\u0644\u0645\u062d\u0627\u062f\u062b\u0627\u062a"));
        searchEdit.setHintTextColor(Color.parseColor("#8E8E93"));
        searchEdit.setTextColor(Color.parseColor("#FFFFFF"));
        searchEdit.setTextSize(14f);
        searchEdit.setSingleLine(true);
        searchEdit.setBackgroundColor(Color.TRANSPARENT);
        searchEdit.setPadding(0, 0, dp(6), 0);
        searchWrap.addView(searchEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ImageView clearSearchBtn = makeIconBtn("close", 22, 10, "#1C1C1E", "#636366", null, new View.OnClickListener() {
            @Override public void onClick(View v) { searchEdit.setText(""); }
        });
        clearSearchBtn.setVisibility(View.GONE);
        searchWrap.addView(clearSearchBtn);

        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swlp.bottomMargin = dp(12);
        sheet.addView(searchWrap, swlp);

        // Inset Grouped iOS List Container (borderless rows + subtle hairline dividers)
        final List<TalqaHubData.AgyConversation> filtered = new ArrayList<>(convs);
        FrameLayout insetContainer = new FrameLayout(this);
        insetContainer.setBackground(makeCard("#242426", 16));
        if (Build.VERSION.SDK_INT >= 21) insetContainer.setClipToOutline(true);

        ListView lv = new ListView(this);
        lv.setDivider(new ColorDrawable(Color.parseColor("#333336")));
        lv.setDividerHeight(Math.max(1, dp(1)));
        lv.setPadding(0, dp(2), 0, dp(2));
        lv.setClipToPadding(false);
        lv.setVerticalScrollBarEnabled(true);
        lv.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        lv.setScrollbarFadingEnabled(true);
        if (Build.VERSION.SDK_INT >= 16) lv.setScrollBarSize(dp(3));
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable thumb = makeCard("#55FFFFFF", 99);
            thumb.setSize(dp(3), dp(36));
            lv.setVerticalScrollbarThumbDrawable(thumb);
        }

        final BaseAdapter listAdapter = new BaseAdapter() {
            @Override public int getCount() { return filtered.size(); }
            @Override public TalqaHubData.AgyConversation getItem(int pos) { return filtered.get(pos); }
            @Override public long getItemId(int pos) { return pos; }

            @Override
            public View getView(int pos, View convertView, ViewGroup parent) {
                final TalqaHubData.AgyConversation c = filtered.get(pos);
                boolean isCur = c.id.equals(currentConvId) || ("latest".equals(currentConvId) && c.active);

                LinearLayout row = new LinearLayout(AntigravityChatActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                Drawable rowBg = new ColorDrawable(Color.parseColor(isCur ? "#2F2F33" : "#242426"));
                row.setBackground(withRipple(rowBg, "#26FFFFFF"));

                // Top Row: Active Blue Dot + Title + Timestamp + Chevron
                LinearLayout topRow = new LinearLayout(AntigravityChatActivity.this);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setGravity(Gravity.CENTER_VERTICAL);

                if (isCur) {
                    View dot = new View(AntigravityChatActivity.this);
                    dot.setBackground(TalqaTheme.card(AntigravityChatActivity.this, pal.accentBg, 99));
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
                    dlp.setMarginEnd(dp(8));
                    topRow.addView(dot, dlp);
                }

                TextView tView = new TextView(AntigravityChatActivity.this);
                tView.setText(c.title);
                tView.setTextColor(Color.parseColor("#FFFFFF"));
                tView.setTextSize(15f);
                tView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                tView.setSingleLine(true);
                tView.setEllipsize(TextUtils.TruncateAt.END);
                topRow.addView(tView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView tm = new TextView(AntigravityChatActivity.this);
                tm.setText(formatRelTime(c.updatedAt));
                tm.setTextColor(Color.parseColor("#8E8E93"));
                tm.setTextSize(12f);
                LinearLayout.LayoutParams tmlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tmlp.setMarginStart(dp(8));
                tmlp.setMarginEnd(dp(4));
                topRow.addView(tm, tmlp);

                ImageView chev = new ImageView(AntigravityChatActivity.this);
                chev.setImageDrawable(sfIcon("chevron_right", 13, "#636366"));
                topRow.addView(chev, new LinearLayout.LayoutParams(dp(13), dp(13)));
                row.addView(topRow);

                // Second Row: App Tag Pill + 2-Line Preview
                LinearLayout subRow = new LinearLayout(AntigravityChatActivity.this);
                subRow.setOrientation(LinearLayout.HORIZONTAL);
                subRow.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                srlp.topMargin = dp(5);
                if (isCur) srlp.setMarginStart(dp(16));

                String tagStr = (c.appTag != null && !c.appTag.isEmpty()) ? c.appTag : "General";
                TextView tagPill = new TextView(AntigravityChatActivity.this);
                tagPill.setText(tagStr);
                tagPill.setTextColor(isCur ? pal.accentInk : pal.textSoft);
                tagPill.setTextSize(10.5f);
                tagPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                tagPill.setPadding(dp(7), dp(2), dp(7), dp(2));
                tagPill.setBackground(TalqaTheme.card(AntigravityChatActivity.this, isCur ? pal.accentBg : pal.surface2, 99));
                LinearLayout.LayoutParams tplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tplp.setMarginEnd(dp(8));
                subRow.addView(tagPill, tplp);

                if (c.preview != null && !c.preview.isEmpty()) {
                    TextView pv = new TextView(AntigravityChatActivity.this);
                    pv.setText(c.preview);
                    pv.setTextColor(Color.parseColor("#8E8E93"));
                    pv.setTextSize(13f);
                    pv.setMaxLines(2);
                    pv.setLineSpacing(dp(1), 1.05f);
                    pv.setEllipsize(TextUtils.TruncateAt.END);
                    subRow.addView(pv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                }
                row.addView(subRow, srlp);

                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        dlg.dismiss();
                        currentConvId = c.id;
                        lastSignature = "";
                        if (isOfflineList) {
                            if (restoreCachedMessages(c.id)) {
                                subTitleTxt.setText(t("Offline · Saved History", "\u0623\u0648\u0641\u0644\u0627\u064a\u0646 \u00b7 \u0633\u062c\u0644 \u0645\u062d\u0641\u0648\u0638"));
                            } else {
                                Toast.makeText(AntigravityChatActivity.this,
                                        t("Not cached offline yet", "\u0647\u0630\u0647 \u0627\u0644\u0645\u062d\u0627\u062f\u062b\u0629 \u063a\u064a\u0631 \u0645\u062d\u0641\u0648\u0638\u0629 \u0623\u0648\u0641\u0644\u0627\u064a\u0646 \u0628\u0639\u062f"),
                                        Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        restoreCachedMessages(c.id);
                        ioExec.execute(new Runnable() {
                            @Override public void run() {
                                boolean sent = false;
                                try {
                                    JSONObject sel = new JSONObject();
                                    sel.put("type", "select");
                                    sel.put("id", c.id);
                                    sent = writeAgyWsJson(sel.toString());
                                } catch (Exception ignored) {}
                                if (!sent) loadMessagesAsync(true);
                            }
                        });
                    }
                });
                return row;
            }
        };
        lv.setAdapter(listAdapter);

        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s != null ? s.toString().trim().toLowerCase(Locale.ROOT) : "";
                clearSearchBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                filtered.clear();
                if (q.isEmpty()) {
                    filtered.addAll(convs);
                } else {
                    for (TalqaHubData.AgyConversation item : convs) {
                        String tStr = item.title != null ? item.title.toLowerCase(Locale.ROOT) : "";
                        String aStr = item.appTag != null ? item.appTag.toLowerCase(Locale.ROOT) : "";
                        String pStr = item.preview != null ? item.preview.toLowerCase(Locale.ROOT) : "";
                        if (tStr.contains(q) || aStr.contains(q) || pStr.contains(q)) {
                            filtered.add(item);
                        }
                    }
                }
                countPill.setText(String.valueOf(filtered.size()));
                listAdapter.notifyDataSetChanged();
            }
        });

        int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.58f);
        insetContainer.addView(lv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        sheet.addView(insetContainer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.bottomMargin = 0;
        scrim.addView(sheet, slp);

        AlphaAnimation fadeIn = new AlphaAnimation(0f, 1f);
        fadeIn.setDuration(180);
        scrim.startAnimation(fadeIn);
        TranslateAnimation slideUp = new TranslateAnimation(
                Animation.RELATIVE_TO_SELF, 0f, Animation.RELATIVE_TO_SELF, 0f,
                Animation.RELATIVE_TO_SELF, 0.28f, Animation.RELATIVE_TO_SELF, 0f);
        slideUp.setDuration(240);
        slideUp.setInterpolator(new DecelerateInterpolator(2.2f));
        sheet.startAnimation(slideUp);

        dlg.setContentView(scrim);
        dlg.show();
    }

    private SpannableStringBuilder renderMarkdownSpannable(String raw) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String[] lines = raw.split("\n", -1);
        Pattern boldPat = Pattern.compile("\\*\\*([^*\\n]+)\\*\\*");
        Pattern codePat = Pattern.compile("`([^`\\n]+)`");

        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            boolean isHeading = false;
            String trim = line.trim();
            if (trim.startsWith("### ")) {
                line = trim.substring(4);
                isHeading = true;
            } else if (trim.startsWith("## ")) {
                line = trim.substring(3);
                isHeading = true;
            } else if (trim.startsWith("# ")) {
                line = trim.substring(2);
                isHeading = true;
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                line = "\u2022 " + line.substring(2);
            } else if (line.startsWith("  - ") || line.startsWith("  * ")) {
                line = "  \u2022 " + line.substring(4);
            }

            int lineStart = sb.length();
            // Process **bold** and `code` sequentially
            StringBuilder cleanLine = new StringBuilder();
            List<int[]> boldSpans = new ArrayList<>();
            List<int[]> codeSpans = new ArrayList<>();

            int pos = 0;
            while (pos < line.length()) {
                Matcher mb = boldPat.matcher(line);
                Matcher mc = codePat.matcher(line);
                boolean fb = mb.find(pos);
                boolean fc = mc.find(pos);
                int nextIdx = -1;
                boolean isB = false;
                if (fb && (!fc || mb.start() <= mc.start())) {
                    nextIdx = mb.start();
                    isB = true;
                } else if (fc) {
                    nextIdx = mc.start();
                    isB = false;
                }
                if (nextIdx < 0) {
                    cleanLine.append(line.substring(pos));
                    break;
                }
                if (nextIdx > pos) {
                    cleanLine.append(line, pos, nextIdx);
                }
                if (isB) {
                    int s = cleanLine.length();
                    cleanLine.append(mb.group(1));
                    boldSpans.add(new int[]{ s, cleanLine.length() });
                    pos = mb.end();
                } else {
                    int s = cleanLine.length();
                    cleanLine.append(mc.group(1));
                    codeSpans.add(new int[]{ s, cleanLine.length() });
                    pos = mc.end();
                }
            }

            sb.append(cleanLine.toString());
            int lineEnd = sb.length();
            if (isHeading && lineEnd > lineStart) {
                sb.setSpan(new StyleSpan(Typeface.BOLD), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(1.08f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(Color.parseColor("#FFFFFF")), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            for (int[] sp : boldSpans) {
                sb.setSpan(new StyleSpan(Typeface.BOLD), lineStart + sp[0], lineStart + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(Color.parseColor("#FFFFFF")), lineStart + sp[0], lineStart + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            for (int[] sp : codeSpans) {
                sb.setSpan(new TypefaceSpan("monospace"), lineStart + sp[0], lineStart + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(Color.parseColor("#24FFFFFF")), lineStart + sp[0], lineStart + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(Color.parseColor("#F4F4F5")), lineStart + sp[0], lineStart + sp[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (li < lines.length - 1) sb.append('\n');
        }
        return sb;
    }

    private View buildRichAssistantCard(final String text) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(2), dp(2), dp(6), dp(2));
        card.setBackground(null);
        card.setLayoutParams(new ListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Pattern fencePat = Pattern.compile("```([a-zA-Z0-9_+-]*)\\s*\\n([\\s\\S]*?)```");
        Matcher m = fencePat.matcher(text);
        int cursor = 0;
        boolean hasParts = false;

        while (m.find()) {
            String before = text.substring(cursor, m.start()).trim();
            if (!before.isEmpty()) {
                TextView tv = new TextView(this);
                tv.setText(renderMarkdownSpannable(before));
                tv.setTextColor(Color.parseColor("#ECECEF"));
                tv.setTextSize(15f);
                tv.setLineSpacing(dp(4), 1.22f);
                tv.setTextIsSelectable(true);
                Linkify.addLinks(tv, Linkify.WEB_URLS);
                tv.setLinkTextColor(Color.parseColor("#FFFFFF"));
                tv.setMovementMethod(LinkMovementMethod.getInstance());
                card.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                hasParts = true;
            }
            String lang = m.group(1) != null ? m.group(1).trim().toUpperCase(Locale.US) : "";
            if (lang.isEmpty()) lang = "CODE";
            final String codeBody = m.group(2) != null ? m.group(2).replaceAll("\\s+$", "") : "";

            LinearLayout codeCard = new LinearLayout(this);
            codeCard.setOrientation(LinearLayout.VERTICAL);
            codeCard.setBackground(makeCard("#141518", 14));
            codeCard.setPadding(dp(12), dp(8), dp(12), dp(10));
            LinearLayout.LayoutParams cclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cclp.topMargin = dp(8);
            cclp.bottomMargin = dp(8);

            LinearLayout ch = new LinearLayout(this);
            ch.setOrientation(LinearLayout.HORIZONTAL);
            ch.setGravity(Gravity.CENTER_VERTICAL);
            ch.setPadding(0, 0, 0, dp(6));

            TextView langTv = new TextView(this);
            langTv.setText(lang);
            langTv.setTextColor(Color.parseColor("#8E8E93"));
            langTv.setTextSize(10.5f);
            langTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            ch.addView(langTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout cpyCodeBtn = new LinearLayout(this);
            cpyCodeBtn.setOrientation(LinearLayout.HORIZONTAL);
            cpyCodeBtn.setGravity(Gravity.CENTER_VERTICAL);
            cpyCodeBtn.setPadding(dp(8), dp(3), dp(8), dp(3));
            cpyCodeBtn.setBackground(withRipple(makeCard("#20FFFFFF", 99), "#33FFFFFF"));
            ImageView cIc = new ImageView(this);
            cIc.setImageDrawable(sfIcon("copy", 11, "#ECECEF"));
            LinearLayout.LayoutParams cilp = new LinearLayout.LayoutParams(dp(12), dp(12));
            cilp.setMarginEnd(dp(4));
            cpyCodeBtn.addView(cIc, cilp);
            TextView cTxt = new TextView(this);
            cTxt.setText(t("Copy", "\u0646\u0633\u062e"));
            cTxt.setTextColor(Color.parseColor("#ECECEF"));
            cTxt.setTextSize(10.5f);
            cpyCodeBtn.addView(cTxt);
            cpyCodeBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { copyText(codeBody); }
            });
            ch.addView(cpyCodeBtn);
            codeCard.addView(ch);

            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            TextView codeTv = new TextView(this);
            codeTv.setText(codeBody);
            codeTv.setTypeface(Typeface.MONOSPACE);
            codeTv.setTextSize(12.5f);
            codeTv.setTextColor(Color.parseColor("#ECECEF"));
            codeTv.setTextIsSelectable(true);
            hsv.addView(codeTv);
            codeCard.addView(hsv);

            card.addView(codeCard, cclp);
            cursor = m.end();
            hasParts = true;
        }

        String tail = text.substring(cursor).trim();
        if (!tail.isEmpty() || !hasParts) {
            TextView tv = new TextView(this);
            tv.setText(renderMarkdownSpannable(tail.isEmpty() ? text : tail));
            tv.setTextColor(Color.parseColor("#ECECEF"));
            tv.setTextSize(15f);
            tv.setLineSpacing(dp(4), 1.22f);
            tv.setTextIsSelectable(true);
            Linkify.addLinks(tv, Linkify.WEB_URLS);
            tv.setLinkTextColor(Color.parseColor("#FFFFFF"));
            tv.setMovementMethod(LinkMovementMethod.getInstance());
            card.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Quiet iOS Copy Icon Button (zero boxy pill, zero divider line)
        ImageView copyIcBtn = makeIconBtn("copy", 28, 13, "#6E6E73", "#00000000", null, new View.OnClickListener() {
            @Override public void onClick(View v) { copyText(text); }
        });
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(dp(28), dp(28));
        cblp.topMargin = dp(4);
        cblp.gravity = Gravity.START;
        card.addView(copyIcBtn, cblp);

        return card;
    }

    private class ChatAdapter extends BaseAdapter {
        @Override public int getCount() { return messages.size() + (isThinking ? 1 : 0); }
        @Override public Object getItem(int pos) { return pos < messages.size() ? messages.get(pos) : null; }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            if (pos >= messages.size()) {
                LinearLayout row = new LinearLayout(AntigravityChatActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(2), dp(4), 0, dp(4));
                View dot = new View(AntigravityChatActivity.this);
                dot.setBackground(makeCard("#8E8E93", 99));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(6));
                dlp.setMarginEnd(dp(8));
                row.addView(dot, dlp);
                TextView tv = new TextView(AntigravityChatActivity.this);
                tv.setText((liveStatus != null && !liveStatus.isEmpty())
                        ? liveStatus
                        : t("Antigravity is thinking...", "Antigravity \u064a\u0641\u0643\u0631 \u0627\u0644\u0622\u0646..."));
                tv.setTextColor(Color.parseColor("#8E8E93"));
                tv.setTextSize(13f);
                row.addView(tv);
                return row;
            }

            final TalqaHubData.AgyMessage m = messages.get(pos);
            boolean isUser = "user".equals(m.role);

            if (isUser) {
                LinearLayout userRow = new LinearLayout(AntigravityChatActivity.this);
                userRow.setOrientation(LinearLayout.HORIZONTAL);
                userRow.setGravity(Gravity.END);
                userRow.setLayoutParams(new ListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView bubble = new TextView(AntigravityChatActivity.this);
                bubble.setText(m.text);
                bubble.setTextSize(15f);
                bubble.setLineSpacing(dp(2), 1.16f);
                bubble.setPadding(dp(15), dp(10), dp(15), dp(10));
                bubble.setMaxWidth(Math.round(getResources().getDisplayMetrics().widthPixels * 0.78f));
                bubble.setTextColor(pal.accentInk);
                bubble.setBackground(makeIosBubble(pal.accentBg, 22, 6));
                bubble.setTextIsSelectable(true);
                bubble.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) { copyText(m.text); return true; }
                });
                userRow.addView(bubble);
                return userRow;
            } else {
                return buildRichAssistantCard(m.text);
            }
        }
    }
}
