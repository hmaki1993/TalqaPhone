package com.talqaphone.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ClipTrampolineActivity extends Activity {
    private static final String TAG = "TalqaClip";
    private boolean started = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        Intent in = getIntent();
        if (in != null && "set_text".equals(in.getStringExtra("mode"))) {
            getWindow().addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            applyClip();
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() { if (!started) applyClip(); }
        }, 350);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !started) applyClip();
    }

    private Uri resolveMediaUri(String rawPath) {
        String p = rawPath.trim();
        if (p.startsWith("/sdcard/")) p = "/storage/emulated/0/" + p.substring(8);
        String lower = p.toLowerCase();
        Uri baseUri;
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".heic")) {
            baseUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        } else if (lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mov")
                || lower.endsWith(".webm") || lower.endsWith(".avi") || lower.endsWith(".3gp")) {
            baseUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        } else {
            baseUri = MediaStore.Files.getContentUri("external");
        }
        Uri found = queryId(baseUri, p);
        if (found == null && !baseUri.equals(MediaStore.Files.getContentUri("external"))) {
            found = queryId(MediaStore.Files.getContentUri("external"), p);
        }
        return found;
    }

    private Uri queryId(Uri baseUri, String fullPath) {
        Cursor c = null;
        try {
            c = getContentResolver().query(baseUri, new String[]{"_id"}, "_data=?", new String[]{fullPath}, null);
            if (c != null && c.moveToFirst()) {
                return Uri.withAppendedPath(baseUri, String.valueOf(c.getLong(0)));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return null;
    }

    private void applyClip() {
        started = true;
        Intent intent = getIntent();
        if (intent == null) { finishSilently(); return; }

        // Mode 0: Native Android Text-Selection Bar -> "Copy to PC" (ACTION_PROCESS_TEXT)
        if (Intent.ACTION_PROCESS_TEXT.equals(intent.getAction())) {
            CharSequence cs = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            if (cs != null && cs.length() > 0) {
                String txt = cs.toString();
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("TalqaPhone", txt));
                } catch (Exception ignored) {}
                TalqaServerService.pushTextToPcAsync(this, txt, true);
            }
            finishSilently();
            return;
        }

        // Mode 1: Share -> Copy to PC (ACTION_SEND text/plain OR image/*)
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String mime = intent.getType();
            if (mime != null && mime.startsWith("image/")) {
                final Uri imgUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (imgUri != null) {
                    pushImageUriToPc(imgUri, mime);
                    return; // finishSilently is called AFTER reading imgUri bytes!
                }
                finishSilently();
                return;
            }
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.isEmpty()) {
                TalqaServerService.pushTextToPcAsync(this, shared, true);
            }
            finishSilently();
            return;
        }

        // Mode 2: 1-Tap "Send Clipboard to PC" from top notification bar (only internal package Intent + secret)
        boolean isInternal = (getPackageName().equals(intent.getPackage())
                || (getCallingPackage() != null && getPackageName().equals(getCallingPackage())))
                && TalqaServerService.INTERNAL_INTENT_SECRET.equals(intent.getStringExtra("internal_secret"));
        if ("push_clip".equals(intent.getStringExtra("mode")) && isInternal) {
            boolean sent = false;
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData cd = cm.getPrimaryClip();
                    if (cd != null && cd.getItemCount() > 0) {
                        ClipData.Item item = cd.getItemAt(0);
                        if (item.getUri() == null) {
                            CharSequence cs = item.getText();
                            if (cs != null && cs.length() > 0 && !cs.toString().startsWith("content://")) {
                                TalqaServerService.pushTextToPcAsync(this, cs.toString(), true);
                                sent = true;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
            if (!sent) TalqaServerService.triggerPushClipWithToast();
            handler.postDelayed(new Runnable() {
                @Override
                public void run() { finishSilently(); }
            }, 60);
            return;
        }

        // Mode 2b: Set plain text from PC -> Phone (internal only)
        if ("set_text".equals(intent.getStringExtra("mode")) && isInternal) {
            String tb64 = intent.getStringExtra("text_b64");
            if (tb64 != null && !tb64.isEmpty()) {
                try {
                    String txt = new String(Base64.decode(tb64, Base64.DEFAULT), StandardCharsets.UTF_8);
                    TalqaServerService.lastReceivedPcClip = txt;
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("TalqaPhone", txt));
                } catch (Exception ignored) {}
            }
            handler.postDelayed(new Runnable() {
                @Override
                public void run() { finishSilently(); }
            }, 40);
            return;
        }

        if (!isInternal) { finishSilently(); return; }
        // Mode 3: File/media URI copy from PC -> Phone (resolve MediaStore off main thread!)
        final String b64 = intent.getStringExtra("paths_b64");
        if (b64 == null || b64.trim().isEmpty()) { finishSilently(); return; }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Uri> uris = new ArrayList<Uri>();
                try {
                    String decoded = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
                    for (String line : decoded.split("\n")) {
                        if (line == null || line.trim().isEmpty()) continue;
                        Uri u = resolveMediaUri(line);
                        if (u != null) uris.add(u);
                    }
                } catch (Exception ignored) {}
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!uris.isEmpty()) {
                            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                java.util.LinkedHashSet<String> mimeSet = new java.util.LinkedHashSet<String>();
                                for (Uri u : uris) {
                                    try {
                                        String mt = getContentResolver().getType(u);
                                        if (mt != null && !mt.isEmpty()) mimeSet.add(mt);
                                    } catch (Exception ignored) {}
                                }
                                if (mimeSet.isEmpty()) mimeSet.add("*/*");
                                String[] mimes = mimeSet.toArray(new String[0]);
                                ClipData clip = new ClipData(new android.content.ClipDescription("TalqaPhone", mimes), new ClipData.Item(uris.get(0)));
                                for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
                                try {
                                    cm.setPrimaryClip(clip);
                                    Log.i(TAG, "Copied " + clip.getItemCount() + " URI(s)");
                                } catch (Exception ignored) {}
                            }
                        }
                        finishSilently();
                    }
                });
            }
        }).start();
    }

    private void pushImageUriToPc(final Uri imgUri, final String hintMime) {
        final Context appCtx = getApplicationContext();
        final android.content.ClipData clip = getIntent() != null ? getIntent().getClipData() : null;
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] capturedBytes = null;
                boolean tooLarge = false;
                String resolvedMime = hintMime;
                java.io.InputStream is = null;
                try {
                    String detected = getContentResolver().getType(imgUri);
                    if (detected != null && detected.startsWith("image/")) resolvedMime = detected;
                    is = getContentResolver().openInputStream(imgUri);
                    if (is != null) {
                        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[32768];
                        int rd;
                        while ((rd = is.read(buf)) > 0) {
                            if (baos.size() + rd > 24 * 1024 * 1024) {
                                tooLarge = true;
                                break;
                            }
                            baos.write(buf, 0, rd);
                        }
                        if (!tooLarge) capturedBytes = baos.toByteArray();
                    }
                } catch (Exception ignored) {
                } finally {
                    if (is != null) try { is.close(); } catch (Exception ignored) {}
                    handler.post(new Runnable() {
                        @Override public void run() { finishSilently(); }
                    });
                }
                if (tooLarge) {
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            android.widget.Toast.makeText(appCtx, "Image too large (>24 MB)", android.widget.Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                }
                if (capturedBytes == null || capturedBytes.length < 200) return;

                String ext = ".png";
                if (resolvedMime != null) {
                    String lm = resolvedMime.toLowerCase();
                    if (lm.contains("jpeg") || lm.contains("jpg")) ext = ".jpg";
                    else if (lm.contains("webp")) ext = ".webp";
                    else if (lm.contains("gif")) ext = ".gif";
                }
                boolean ok = false;
                try {
                    android.content.SharedPreferences prefs = appCtx.getSharedPreferences("talqa_phone", MODE_PRIVATE);
                    String baseUrl = TalqaLinkManager.getActivePcBaseUrl(appCtx);
                    String edgeIp = prefs.getString("remote_edge_ip", "");
                    String token = prefs.getString("token", "");
                    if (!baseUrl.isEmpty()) {
                        String fullUrl = baseUrl + "/api/phone-screenshot?name=shared_" + System.currentTimeMillis() + ext;
                        if (baseUrl.startsWith("https://")) {
                            int code = RemoteRendezvous.postWithDnsFallback(fullUrl, edgeIp, token, "application/octet-stream", capturedBytes, 15000);
                            ok = (code >= 200 && code < 300);
                        } else {
                            java.net.HttpURLConnection conn = null;
                            try {
                                conn = (java.net.HttpURLConnection) new java.net.URL(fullUrl).openConnection();
                                conn.setRequestMethod("POST");
                                conn.setDoOutput(true);
                                conn.setConnectTimeout(4500);
                                conn.setReadTimeout(12000);
                                conn.setRequestProperty("Content-Type", "application/octet-stream");
                                conn.setRequestProperty("X-Talqa-Token", token);
                                conn.setFixedLengthStreamingMode(capturedBytes.length);
                                java.io.OutputStream os = conn.getOutputStream();
                                os.write(capturedBytes);
                                os.flush();
                                os.close();
                                ok = (conn.getResponseCode() == 200);
                            } finally {
                                if (conn != null) conn.disconnect();
                            }
                        }
                    }
                } catch (Exception ignored) {}
                final boolean finalOk = ok;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        android.widget.Toast.makeText(appCtx,
                                finalOk ? "Image copied to PC!" : "PC not reachable",
                                android.widget.Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private void finishSilently() {
        handler.removeCallbacksAndMessages(null);
        finish();
        overridePendingTransition(0, 0);
    }
}
