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
        boolean isExplicitWake = "com.talqaphone.app.ACTION_WAKE".equals(act)
                && intent.getComponent() != null
                && context.getPackageName().equals(intent.getComponent().getPackageName());
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                && !Intent.ACTION_BOOT_COMPLETED.equals(act)
                && !isExplicitWake) return;

        try {
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
                try {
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
