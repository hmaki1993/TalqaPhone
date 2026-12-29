package com.talqaphone.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;

/**
 * Transparent 1-tap Activity that requests Android MediaProjection permission
 * and hands the token straight to ScreenMirrorService (foregroundServiceType="mediaProjection").
 */
public class ScreenCapturePermissionActivity extends Activity {
    private static final String TAG = "TalqaScrPerm";
    private static final int REQ_MEDIA_PROJ = 9101;
    private boolean launched = false;
    private boolean resultDispatched = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(true);
                setTurnScreenOn(true);
            } else {
                getWindow().addFlags(
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                );
            }
        } catch (Exception ignored) {}

        if (savedInstanceState != null) {
            launched = savedInstanceState.getBoolean("launched", false);
        }
        if (!launched) {
            launched = true;
            requestProjection();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("launched", launched);
    }

    private void requestProjection() {
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                resultDispatched = true;
                ScreenMirrorService.notifyPermissionResult(false);
                finish();
                return;
            }
            Intent captureIntent;
            if (Build.VERSION.SDK_INT >= 34) {
                captureIntent = mpm.createScreenCaptureIntent(
                        MediaProjectionConfig.createConfigForDefaultDisplay()
                );
            } else {
                captureIntent = mpm.createScreenCaptureIntent();
            }
            startActivityForResult(captureIntent, REQ_MEDIA_PROJ);
        } catch (Exception e) {
            Log.e(TAG, "requestProjection failed: " + e.getMessage());
            resultDispatched = true;
            ScreenMirrorService.notifyPermissionResult(false);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJ) {
            resultDispatched = true;
            if (resultCode == RESULT_OK && data != null) {
                try {
                    Intent svc = new Intent(this, ScreenMirrorService.class);
                    svc.setAction(ScreenMirrorService.ACTION_INIT_PROJECTION);
                    svc.putExtra(ScreenMirrorService.EXTRA_RESULT_CODE, resultCode);
                    svc.putExtra(ScreenMirrorService.EXTRA_RESULT_DATA, data);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(svc);
                    } else {
                        startService(svc);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to start ScreenMirrorService: " + e.getMessage());
                    ScreenMirrorService.notifyPermissionResult(false);
                }
            } else {
                ScreenMirrorService.notifyPermissionResult(false);
            }
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        if (!resultDispatched && isFinishing()) {
            resultDispatched = true;
            ScreenMirrorService.notifyPermissionResult(false);
        }
        super.onDestroy();
    }
}
