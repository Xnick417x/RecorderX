package com.zygisk_enc.RecorderX;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Tracks active recording outputs so recordings survive lmkd SIGKILL via fMP4
public final class RecordingRecoveryHelper {
    private static final String TAG = "RecorderX_Recovery";
    private static final String PREFS_NAME = "recording_recovery_prefs";
    private static final String KEY_PENDING_URI = "pending_uri";
    private static final String KEY_PENDING_PATH = "pending_path";
    private static final String KEY_PENDING_DISPLAY = "pending_display";
    private static final String KEY_PENDING_SAF = "pending_saf";
    private static final long MIN_RECOVERABLE_BYTES = 4096L;

    private static final Object RECOVERY_LOCK = new Object();
    private static final ExecutorService RECOVERY_EXECUTOR = Executors.newSingleThreadExecutor();

    private RecordingRecoveryHelper() {}

    // Persist synchronously so the pending marker survives an abrupt SIGKILL
    public static void markRecordingActive(
            Context context,
            Uri outputUri,
            String outputPath,
            String displayPath,
            boolean isSaf) {
        if (context == null) return;
        synchronized (RECOVERY_LOCK) {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit()
                    .putString(KEY_PENDING_URI, outputUri != null ? outputUri.toString() : "")
                    .putString(KEY_PENDING_PATH, outputPath != null ? outputPath : "")
                    .putString(KEY_PENDING_DISPLAY, displayPath != null ? displayPath : "")
                    .putBoolean(KEY_PENDING_SAF, isSaf)
                    .commit();
        }
    }

    // Clear synchronously so a cleanly saved or low-RAM video never double-notifies
    public static void clearRecordingActive(Context context) {
        if (context == null) return;
        synchronized (RECOVERY_LOCK) {
            context.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit();
        }
    }

    public static void recoverIfNeeded(Context context) {
        if (context == null || RecorderService.isRecording()) return;
        final Context appCtx = context.getApplicationContext();
        final String uriStr;
        final String path;
        final String displayPath;
        final boolean isSaf;
        synchronized (RECOVERY_LOCK) {
            SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            uriStr = prefs.getString(KEY_PENDING_URI, "");
            path = prefs.getString(KEY_PENDING_PATH, "");
            if ((uriStr == null || uriStr.isEmpty()) && (path == null || path.isEmpty())) {
                return;
            }
            displayPath = prefs.getString(KEY_PENDING_DISPLAY, "");
            isSaf = prefs.getBoolean(KEY_PENDING_SAF, false);
            prefs.edit().clear().commit();
        }

        RECOVERY_EXECUTOR.execute(() -> {
            if (RecorderService.isRecording()) return;
            Uri uri = (uriStr != null && !uriStr.isEmpty()) ? Uri.parse(uriStr) : null;
            String filePath = (path != null && !path.isEmpty()) ? path : null;
            long bytes = probeSize(appCtx, uri, filePath);
            if (bytes < MIN_RECOVERABLE_BYTES) {
                Log.i(TAG, "Deleting empty interrupted recording (" + bytes + " bytes)");
                RecordingStorageHelper.deleteOutput(appCtx, uri, filePath);
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null && !isSaf) {
                try {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Video.Media.IS_PENDING, 0);
                    appCtx.getContentResolver().update(uri, values, null, null);
                } catch (Exception e) {
                    Log.w(TAG, "Failed clearing IS_PENDING during recovery", e);
                }
            }
            Log.i(TAG, "Recovered interrupted fMP4 recording (" + bytes + " bytes): "
                    + (uri != null ? uri : filePath));
            String dir = (displayPath != null && !displayPath.isEmpty())
                    ? displayPath
                    : RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
            RecorderService.postSavedRecordingNotification(
                    appCtx,
                    filePath,
                    uri,
                    appCtx.getString(R.string.notif_recovered_title),
                    appCtx.getString(R.string.notif_recovered_text, dir));
        });
    }

    private static long probeSize(Context ctx, Uri uri, String filePath) {
        if (uri != null) {
            try (AssetFileDescriptor afd = ctx.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (afd != null && afd.getLength() >= 0L) {
                    return afd.getLength();
                }
            } catch (Exception e) {
                Log.w(TAG, "Unable to probe pending URI size: " + e.getMessage());
            }
        }
        if (filePath != null) {
            File f = new File(filePath);
            if (f.exists()) return f.length();
        }
        return -1L;
    }
}
