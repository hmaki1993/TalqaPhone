package com.talqaphone.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

public class TalqaKeepAliveJobService extends JobService {
    private static final String TAG = "TalqaWatchdog";
    public static final int JOB_ID_PERIODIC = 87910;
    public static final int JOB_ID_RECOVERY = 87911;

    public static void schedulePeriodic(Context context) {
        try {
            Context appCtx = context.getApplicationContext();
            JobScheduler js = (JobScheduler) appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (js.getPendingJob(JOB_ID_PERIODIC) != null) return;
            ComponentName cn = new ComponentName(appCtx, TalqaKeepAliveJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID_PERIODIC, cn)
                    .setPeriodic(15L * 60L * 1000L)
                    .setPersisted(true)
                    .build();
            int res = js.schedule(info);
            Log.i(TAG, "Scheduled periodic keep-alive job: " + (res == JobScheduler.RESULT_SUCCESS));
        } catch (Exception e) {
            Log.w(TAG, "schedulePeriodic failed: " + e.getMessage());
        }
    }

    public static void scheduleImmediateRecovery(Context context) {
        try {
            Context appCtx = context.getApplicationContext();
            JobScheduler js = (JobScheduler) appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(appCtx, TalqaKeepAliveJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID_RECOVERY, cn)
                    .setMinimumLatency(1500L)
                    .setOverrideDeadline(3500L)
                    .build();
            int res = js.schedule(info);
            Log.i(TAG, "Scheduled immediate recovery job: " + (res == JobScheduler.RESULT_SUCCESS));
        } catch (Exception e) {
            Log.w(TAG, "scheduleImmediateRecovery failed: " + e.getMessage());
        }
    }

    public static void cancelAll(Context context) {
        try {
            Context appCtx = context.getApplicationContext();
            JobScheduler js = (JobScheduler) appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            js.cancel(JOB_ID_PERIODIC);
            js.cancel(JOB_ID_RECOVERY);
        } catch (Exception ignored) {}
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        SharedPreferences prefs = getSharedPreferences("talqa_phone", MODE_PRIVATE);
        boolean paired = prefs.getBoolean("paired_ok", false)
                && (!prefs.getString("pc_host", "").isEmpty() || !prefs.getString("remote_url", "").isEmpty());
        if (!paired) {
            cancelAll(this);
            return false;
        }
        if (!TalqaServerService.isRunning) {
            Log.i(TAG, "Watchdog restarting TalqaServerService");
            TalqaServerService.startServiceCompat(this);
        }
        schedulePeriodic(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
