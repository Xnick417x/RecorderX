package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.Log;

public final class ShowTouchesHelper {
    private static final String TAG = "RecorderX_Touches";
    private static final String SETTING_KEY = "show_touches";
    private static final String PREF_RESTORE_NEEDED = "show_touches_restore_needed";
    private static volatile boolean didEnableInSession = false;

    private ShowTouchesHelper() {
    }

    public static boolean hasWriteSecureSettings(Context context) {
        return context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean canControl(Context context) {
        return hasWriteSecureSettings(context) || ShizukuHelper.isActive(context);
    }

    public static void enableForRecording(Context context) {
        Context app = context.getApplicationContext();
        int current = Settings.System.getInt(app.getContentResolver(), SETTING_KEY, 0);
        if (current == 1) {
            return;
        }
        if (writeSetting(app, 1)) {
            didEnableInSession = true;
            setRestoreNeeded(app, true);
        }
    }

    public static void restoreAfterRecording(Context context) {
        Context app = context.getApplicationContext();
        if (!didEnableInSession && !isRestoreNeeded(app)) {
            return;
        }
        didEnableInSession = false;
        setRestoreNeeded(app, false);
        writeSetting(app, 0);
    }

    private static boolean writeSetting(Context context, int value) {
        if (ShizukuHelper.isActive(context)) {
            ShizukuHelper.execAsync(context, "settings put system " + SETTING_KEY + " " + value);
            return true;
        }
        if (hasWriteSecureSettings(context)) {
            try {
                Settings.System.putInt(context.getContentResolver(), SETTING_KEY, value);
                return true;
            } catch (Exception e) {
                Log.w(TAG, "Settings.System.putInt failed: " + e.getMessage());
            }
        }
        return false;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("recorderx_settings", Context.MODE_PRIVATE);
    }

    private static boolean isRestoreNeeded(Context context) {
        return prefs(context).getBoolean(PREF_RESTORE_NEEDED, false);
    }

    private static void setRestoreNeeded(Context context, boolean needed) {
        prefs(context).edit().putBoolean(PREF_RESTORE_NEEDED, needed).apply();
    }
}
