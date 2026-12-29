package com.talqaphone.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;

public class BootAndUpdateReceiver extends BroadcastReceiver {
    private static final String TAG = "TalqaBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String act = intent.getAction();
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                && !Intent.ACTION_BOOT_COMPLETED.equals(act)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(act)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(act)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(act)
                && !"com.talqaphone.app.ACTION_WAKE".equals(act)) return;

        if (Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(act)) {
            return; // Credential-encrypted SharedPreferences are locked before user unlock; wait for ACTION_BOOT_COMPLETED
        }
        try {
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
                try {
                    File f1 = new File(context.getCacheDir(), "TalqaPhone_update.apk");
                    if (f1.exists()) f1.delete();
                    File ext = context.getExternalCacheDir();
                    if (ext != null) {
                        File f2 = new File(ext, "TalqaPhone_update.apk");
                        if (f2.exists()) f2.delete();
                    }
                    context.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE)
                            .edit().remove("pending_update_url").remove("pending_update_ver").apply();
                } catch (Exception ignored) {}
            }

            SharedPreferences prefs = context.getSharedPreferences("talqa_phone", Context.MODE_PRIVATE);
            boolean paired = prefs.getBoolean("paired_ok", false)
                    && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty());
            if (!paired) return;
            Log.i(TAG, "Receiver triggered (" + act + ") — ensuring TalqaServerService is running");
            TalqaServerService.startServiceCompat(context);
            TalqaKeepAliveJobService.schedulePeriodic(context);
        } catch (Exception e) {
            Log.w(TAG, "BootAndUpdateReceiver error: " + e.getMessage());
        }
    }
}
