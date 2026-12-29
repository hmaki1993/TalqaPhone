package com.talqaphone.app;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TalqaNotifListenerService extends NotificationListenerService {
    private static final String TAG = "TalqaNotif";
    private static volatile TalqaNotifListenerService instance = null;
    private static final ExecutorService pushExec = Executors.newSingleThreadExecutor();
    private static final ConcurrentHashMap<String, ReplySlot> replySlots = new ConcurrentHashMap<String, ReplySlot>();
    private static final ConcurrentHashMap<String, String> appLabelCache = new ConcurrentHashMap<String, String>();

    private static class ReplySlot {
        final PendingIntent intent;
        final RemoteInput remoteInput;
        final String label;
        ReplySlot(PendingIntent pi, RemoteInput ri, String lbl) {
            this.intent = pi;
            this.remoteInput = ri;
            this.label = lbl;
        }
    }

    public static boolean isEnabled(Context ctx) {
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (flat == null || flat.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx, TalqaNotifListenerService.class);
            String full = cn.flattenToString();
            String shortName = cn.flattenToShortString();
            return flat.contains(full) || flat.contains(shortName) || flat.contains(ctx.getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        Log.i(TAG, "NotificationListener connected");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        if (instance == this) instance = null;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        try {
            JSONObject obj = serializeSbn(this, sbn);
            if (obj == null) return;
            pushNotifToPc(this, "posted", obj);
        } catch (Exception e) {
            Log.w(TAG, "onNotificationPosted err: " + e.getMessage());
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        try {
            String key = sbn.getKey();
            if (key != null) replySlots.remove(key);
            JSONObject obj = new JSONObject();
            obj.put("key", key != null ? key : "");
            obj.put("pkg", sbn.getPackageName() != null ? sbn.getPackageName() : "");
            pushNotifToPc(this, "removed", obj);
        } catch (Exception ignored) {}
    }

    private static boolean shouldSkip(Context ctx, StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals(ctx.getPackageName())) return true;
        if (pkg.equals("android") || pkg.equals("com.android.systemui")) return true;
        Notification n = sbn.getNotification();
        if (n == null) return true;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return true;
        Bundle ex = n.extras;
        if (ex == null) return true;
        CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence b = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (b == null || b.length() == 0) b = ex.getCharSequence(Notification.EXTRA_TEXT);
        if ((t == null || t.length() == 0) && (b == null || b.length() == 0)) return true;
        return false;
    }

    private static String getAppLabel(Context ctx, String pkg) {
        String cached = appLabelCache.get(pkg);
        if (cached != null) return cached;
        String label = pkg;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) label = cs.toString();
        } catch (Exception ignored) {}
        appLabelCache.put(pkg, label);
        return label;
    }

    private static ReplySlot extractReplySlot(Notification n) {
        if (n == null || n.actions == null) return null;
        for (Notification.Action act : n.actions) {
            if (act == null || act.actionIntent == null) continue;
            RemoteInput[] ris = act.getRemoteInputs();
            if (ris != null && ris.length > 0 && ris[0] != null) {
                String lbl = act.title != null ? act.title.toString() : "Reply";
                return new ReplySlot(act.actionIntent, ris[0], lbl);
            }
        }
        return null;
    }

    private static JSONObject serializeSbn(Context ctx, StatusBarNotification sbn) {
        if (shouldSkip(ctx, sbn)) return null;
        try {
            Notification n = sbn.getNotification();
            Bundle ex = n.extras;
            String key = sbn.getKey() != null ? sbn.getKey() : (sbn.getPackageName() + ":" + sbn.getId());
            String pkg = sbn.getPackageName();
            CharSequence titleCs = ex.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence bigCs = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            CharSequence textCs = (bigCs != null && bigCs.length() > 0) ? bigCs : ex.getCharSequence(Notification.EXTRA_TEXT);
            CharSequence subCs = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);

            // Extract full multi-line / MessagingStyle messages (WhatsApp, Telegram, SMS threads)
            StringBuilder fullSb = new StringBuilder();
            try {
                android.os.Parcelable[] msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
                if (msgs != null && msgs.length > 0) {
                    for (android.os.Parcelable p : msgs) {
                        if (!(p instanceof Bundle)) continue;
                        Bundle mb = (Bundle) p;
                        CharSequence mt = mb.getCharSequence("text");
                        CharSequence sender = mb.getCharSequence("sender");
                        if (mt == null || mt.length() == 0) continue;
                        if (fullSb.length() > 0) fullSb.append("\n");
                        if (sender != null && sender.length() > 0 && (titleCs == null || !sender.toString().equals(titleCs.toString()))) {
                            fullSb.append(sender).append(": ");
                        }
                        fullSb.append(mt);
                    }
                }
            } catch (Exception ignored) {}
            if (fullSb.length() == 0) {
                try {
                    CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                    if (lines != null && lines.length > 0) {
                        for (CharSequence ln : lines) {
                            if (ln == null || ln.length() == 0) continue;
                            if (fullSb.length() > 0) fullSb.append("\n");
                            fullSb.append(ln);
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (fullSb.length() == 0 && textCs != null) {
                fullSb.append(textCs);
            }

            ReplySlot rs = extractReplySlot(n);
            if (rs != null) replySlots.put(key, rs);

            JSONObject obj = new JSONObject();
            obj.put("key", key);
            obj.put("pkg", pkg);
            obj.put("appName", getAppLabel(ctx, pkg));
            obj.put("title", titleCs != null ? titleCs.toString() : "");
            obj.put("text", textCs != null ? textCs.toString() : "");
            obj.put("fullText", fullSb.toString());
            obj.put("subText", subCs != null ? subCs.toString() : "");
            obj.put("time", sbn.getPostTime());
            obj.put("ongoing", sbn.isOngoing());
            obj.put("canReply", rs != null);
            obj.put("replyLabel", rs != null ? rs.label : "");
            return obj;
        } catch (Exception e) {
            return null;
        }
    }

    public static JSONArray getActiveNotificationsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        TalqaNotifListenerService svc = instance;
        if (svc == null) return arr;
        try {
            StatusBarNotification[] list = svc.getActiveNotifications();
            if (list == null) return arr;
            for (StatusBarNotification sbn : list) {
                JSONObject o = serializeSbn(ctx, sbn);
                if (o != null) arr.put(o);
            }
        } catch (Exception e) {
            Log.w(TAG, "getActiveNotifications err: " + e.getMessage());
        }
        return arr;
    }

    public static boolean sendReply(Context ctx, String key, String replyText) {
        if (key == null || key.isEmpty() || replyText == null || replyText.trim().isEmpty()) return false;
        ReplySlot slot = replySlots.get(key);
        if (slot == null) {
            TalqaNotifListenerService svc = instance;
            if (svc != null) {
                try {
                    StatusBarNotification[] list = svc.getActiveNotifications();
                    if (list != null) {
                        for (StatusBarNotification sbn : list) {
                            if (key.equals(sbn.getKey())) {
                                slot = extractReplySlot(sbn.getNotification());
                                if (slot != null) replySlots.put(key, slot);
                                break;
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
        if (slot == null || slot.intent == null || slot.remoteInput == null) return false;
        try {
            Intent fillIn = new Intent();
            Bundle results = new Bundle();
            results.putCharSequence(slot.remoteInput.getResultKey(), replyText);
            RemoteInput.addResultsToIntent(new RemoteInput[]{slot.remoteInput}, fillIn, results);
            slot.intent.send(ctx, 0, fillIn);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "sendReply failed: " + e.getMessage());
            return false;
        }
    }

    public static boolean dismiss(String key) {
        TalqaNotifListenerService svc = instance;
        if (svc == null || key == null || key.isEmpty()) return false;
        try {
            svc.cancelNotification(key);
            replySlots.remove(key);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "dismiss failed: " + e.getMessage());
            return false;
        }
    }

    public static boolean dismissAll() {
        TalqaNotifListenerService svc = instance;
        if (svc == null) return false;
        try {
            svc.cancelAllNotifications();
            replySlots.clear();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "dismissAll failed: " + e.getMessage());
            return false;
        }
    }

    public static MediaController findMediaControllerFromNotifs(Context ctx) {
        TalqaNotifListenerService svc = instance;
        if (svc == null) return null;
        try {
            StatusBarNotification[] list = svc.getActiveNotifications();
            if (list == null) return null;
            MediaController fallback = null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null || sbn.getNotification() == null || sbn.getNotification().extras == null) continue;
                MediaSession.Token tok = sbn.getNotification().extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                if (tok != null) {
                    MediaController mc = new MediaController(ctx, tok);
                    PlaybackState ps = mc.getPlaybackState();
                    if (ps != null && (ps.getState() == PlaybackState.STATE_PLAYING || ps.getState() == PlaybackState.STATE_BUFFERING)) {
                        return mc;
                    }
                    if (fallback == null) fallback = mc;
                }
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }

    public static String[] findMediaNotifMeta(Context ctx) {
        TalqaNotifListenerService svc = instance;
        if (svc == null) return null;
        try {
            StatusBarNotification[] list = svc.getActiveNotifications();
            if (list == null) return null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null || sbn.getNotification() == null || sbn.getNotification().extras == null) continue;
                Bundle ex = sbn.getNotification().extras;
                boolean isMedia = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION) != null
                        || Notification.CATEGORY_TRANSPORT.equals(sbn.getNotification().category);
                if (!isMedia) continue;
                CharSequence t = ex.getCharSequence(Notification.EXTRA_TITLE);
                CharSequence a = ex.getCharSequence(Notification.EXTRA_TEXT);
                String title = t != null ? t.toString().trim() : "";
                String artist = a != null ? a.toString().trim() : "";
                String app = getAppLabel(ctx, sbn.getPackageName());
                if (!title.isEmpty()) return new String[]{title, artist, app};
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void pushNotifToPc(final Context ctx, final String event, final JSONObject notifObj) {
        pushExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String baseUrl = TalqaLinkManager.getActivePcBaseUrl(ctx);
                    if (baseUrl == null || baseUrl.isEmpty()) return;
                    SharedPreferences prefs = ctx.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
                    String tok = prefs.getString("token", "");
                    if (tok.isEmpty()) return;

                    JSONObject payload = new JSONObject();
                    payload.put("event", event);
                    payload.put("notif", notifObj);
                    byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);

                    String fullUrl = baseUrl + "/api/phone-notif";
                    if (baseUrl.startsWith("https://")) {
                        String edgeIp = prefs.getString("remote_edge_ip", "");
                        RemoteRendezvous.postWithDnsFallback(fullUrl, edgeIp, tok, "application/json; charset=utf-8", body, 4000);
                    } else {
                        HttpURLConnection conn = null;
                        try {
                            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
                            conn.setRequestMethod("POST");
                            conn.setConnectTimeout(2500);
                            conn.setReadTimeout(2500);
                            conn.setDoOutput(true);
                            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                            conn.setRequestProperty("X-Talqa-Token", tok);
                            conn.setFixedLengthStreamingMode(body.length);
                            OutputStream os = conn.getOutputStream();
                            os.write(body);
                            os.flush();
                            os.close();
                            try { conn.getResponseCode(); } catch (Exception ignored) {}
                        } finally {
                            if (conn != null) conn.disconnect();
                        }
                    }
                } catch (Exception ignored) {}
            }
        });
    }
}
