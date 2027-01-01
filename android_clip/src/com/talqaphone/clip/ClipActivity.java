package com.talqaphone.clip;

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

public class ClipActivity extends Activity {
    private static final String TAG = "TalqaClip";
    private boolean started = false;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!started) {
                    applyClipSequence();
                }
            }
        }, 450);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !started) {
            applyClipSequence();
        }
    }

    private Uri resolveMediaUri(String rawPath) {
        String p = rawPath.trim();
        if (p.startsWith("/sdcard/")) {
            p = "/storage/emulated/0/" + p.substring(8);
        }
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
            c = getContentResolver().query(
                    baseUri,
                    new String[]{"_id"},
                    "_data=?",
                    new String[]{fullPath},
                    null
            );
            if (c != null && c.moveToFirst()) {
                long id = c.getLong(0);
                return Uri.withAppendedPath(baseUri, String.valueOf(id));
            }
        } catch (Exception e) {
            Log.e(TAG, "Query failed for " + fullPath + ": " + e.getMessage());
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        return null;
    }

    private void applyClipSequence() {
        started = true;
        Intent intent = getIntent();
        if (intent == null) { finishSilently(); return; }
        String b64 = intent.getStringExtra("paths_b64");
        if (b64 == null || b64.trim().isEmpty()) { finishSilently(); return; }

        final String decoded;
        try {
            decoded = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e(TAG, "Base64 decode failed", e);
            finishSilently();
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                String[] lines = decoded.split("\n");
                final List<Uri> uris = new ArrayList<Uri>();
                for (String line : lines) {
                    if (line == null || line.trim().isEmpty()) continue;
                    Uri u = resolveMediaUri(line);
                    if (u != null) uris.add(u);
                    else Log.w(TAG, "Not indexed in MediaStore: " + line);
                }

                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (uris.isEmpty()) {
                            finishSilently();
                            return;
                        }

                        final ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm == null) {
                            finishSilently();
                            return;
                        }

                        // Put ALL selected image URIs into a single ClipData (instant ~25ms, zero repeated toasts!).
                        // FashaKeyboard's ClipboardManager loops through clip.itemCount and saves EVERY image into its Clipboard History!
                        ClipData clip = null;
                        for (int i = 0; i < uris.size(); i++) {
                            Uri u = uris.get(i);
                            if (clip == null) {
                                clip = ClipData.newUri(getContentResolver(), "TalqaPhone", u);
                            } else {
                                clip.addItem(new ClipData.Item(u));
                            }
                        }
                        if (clip != null) {
                            try {
                                cm.setPrimaryClip(clip);
                                Log.i(TAG, "Copied " + clip.getItemCount() + " URI(s) in 1 ClipData");
                            } catch (Exception e) {
                                Log.e(TAG, "setPrimaryClip failed: " + e.getMessage());
                            }
                        }
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() { finishSilently(); }
                        }, 60);
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void finishSilently() {
        handler.removeCallbacksAndMessages(null);
        finish();
        overridePendingTransition(0, 0);
    }
}
