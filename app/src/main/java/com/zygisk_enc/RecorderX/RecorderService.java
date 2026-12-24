package com.zygisk_enc.RecorderX;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.provider.MediaStore;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;
import java.io.File;

public class RecorderService extends Service {
    private static final String TAG = "RecorderX_Service";
    private static final int NOTIFICATION_ID = 1;
    static final int SAVED_NOTIFICATION_ID = 2;
    private static final int IDLE_NOTIFICATION_ID = 3;
    private static final String CHANNEL_ID = "recorder_channel";
    private static final String SAVED_CHANNEL_ID = "saved_channel";
    private static final String IDLE_CHANNEL_ID = "bubble_channel_v2";

    public static final String ACTION_START = "ACTION_START";
    public static final String ACTION_STOP = "ACTION_STOP";
    public static final String ACTION_PAUSE = "ACTION_PAUSE";
    public static final String ACTION_RESUME = "ACTION_RESUME";
    public static final String ACTION_DELETE = "ACTION_DELETE";
    public static final String ACTION_TOGGLE_BUBBLE = "ACTION_TOGGLE_BUBBLE";
    public static final String ACTION_SYNC_BUBBLE = "ACTION_SYNC_BUBBLE";
    public static final String EXTRA_RESTORE_DISMISSED = "restore_dismissed";
    public static final String ACTION_DISABLE_BUBBLE = "ACTION_DISABLE_BUBBLE";
    public static final String EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE";
    public static final String EXTRA_DATA = "EXTRA_DATA";
    public static final String EXTRA_OVERRIDE_RESOLUTION = "EXTRA_OVERRIDE_RESOLUTION";

    private static boolean isRecording = false;
    private static int resultCode;
    private static Intent projectionData;
    private static RecorderService activeInstance;

    public static RecorderService getInstance() {
        return activeInstance;
    }

    private static final long CAPTURE_START_SETTLE_DELAY_MS = 350L;
    private static final long MIN_START_FREE_BYTES = 50L * 1024L * 1024L;
    private static final long LOW_STORAGE_STOP_BYTES = 150L * 1024L * 1024L;
    private static final long STORAGE_CHECK_INTERVAL_MS = 5000L;

    public static void refreshFloatingTheme() {
        RecorderService instance = activeInstance;
        if (instance != null) {
            if (instance.floatingController != null) {
                instance.floatingController.refreshTheme();
            }
            StatsOverlayController.refreshActiveTheme(instance);
        }
    }

    public static void syncAudioMixBalance(int balanceIdx) {
        RecorderService instance = activeInstance;
        if (instance != null && instance.recordingSession != null) {
            instance.recordingSession.setAudioMixBalance(balanceIdx);
        }
    }

    private RecordingSession recordingSession;
    private FloatingController floatingController;
    private boolean isBubbleHidden = false;
    private int latestStartId = 0;
    private android.os.PowerManager.WakeLock wakeLock;
    private boolean isTaskRemovedFromRecents = false;
    private volatile int activeSessionAudioSource = -1;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingStartRunnable;
    private Runnable countdownTickRunnable;
    private android.widget.TextView countdownOverlayView;
    private android.media.projection.MediaProjection pendingProjection;
    private android.media.projection.MediaProjection.Callback pendingProjectionCallback;
    private android.content.BroadcastReceiver screenOffReceiver;
    private android.content.BroadcastReceiver standbyScreenReceiver;
    private Object thermalListener;
    private int baselineVideoBitrateBps = 0;
    private int activeThermalScalePct = 100;
    private final Runnable storageGuardRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isRecording || recordingSession == null) return;
            long freeBytes = RecordingStorageHelper.getAvailableStorageBytes(RecorderService.this);
            if (freeBytes < LOW_STORAGE_STOP_BYTES) {
                Log.w(TAG, "Low storage detected (" + (freeBytes / (1024L * 1024L)) + " MB); auto-saving");
                stopRecording(R.string.notif_low_storage_saved_title);
                return;
            }
            mainHandler.postDelayed(this, STORAGE_CHECK_INTERVAL_MS);
        }
    };

    @SuppressWarnings("deprecation")
    private void acquireWakeLock() {
        if (wakeLock == null) {
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ON_AFTER_RELEASE, "RecorderX:ScreenWakeLock");
                    wakeLock.acquire(10 * 60 * 60 * 1000L);
                    Log.d(TAG, "Screen WakeLock acquired successfully.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to acquire Screen WakeLock", e);
            }
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                    Log.d(TAG, "WakeLock released.");
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to release WakeLock", e);
            }
            wakeLock = null;
        }
    }

    public interface RecordingStateListener {
        void onStateChanged(boolean isRecording);
    }

    private static final java.util.List<RecordingStateListener> stateListeners = new java.util.ArrayList<>();

    public static void registerStateListener(RecordingStateListener listener) {
        synchronized (stateListeners) {
            stateListeners.add(listener);
            listener.onStateChanged(isRecording);
        }
    }

    public static void unregisterStateListener(RecordingStateListener listener) {
        synchronized (stateListeners) {
            stateListeners.remove(listener);
        }
    }

    @androidx.annotation.VisibleForTesting
    static void setRecordingForTesting(boolean recording) {
        isRecording = recording;
    }

    @androidx.annotation.VisibleForTesting
    static void resetForTesting() {
        isRecording = false;
        resultCode = 0;
        projectionData = null;
        activeInstance = null;
        synchronized (stateListeners) {
            stateListeners.clear();
        }
    }

    private void notifyStateChanged() {
        mainHandler.post(() -> {
            synchronized (stateListeners) {
                for (RecordingStateListener listener : stateListeners) {
                    listener.onStateChanged(isRecording);
                }
            }
        });
        QuickRecordWidgetProvider.updateAllWidgets(this);
        ControlCenterWidgetProvider.updateAllWidgets(this);
    }

    public static boolean isRecording() { return isRecording; }

    public static void syncFloatingBubble(Context context) {
        syncFloatingBubble(context, false);
    }

    public static void syncFloatingBubble(Context context, boolean restoreDismissed) {
        SettingsManager settings = new SettingsManager(context);
        boolean wantsStandby = settings.isFloatingControlEnabled()
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(context));
        if (!isRecording && !wantsStandby && activeInstance == null) {
            return;
        }
        Intent intent = new Intent(context, RecorderService.class);
        intent.setAction(ACTION_SYNC_BUBBLE);
        intent.putExtra(EXTRA_RESTORE_DISMISSED, restoreDismissed);
        try {
            if (activeInstance == null && wantsStandby) {
                androidx.core.content.ContextCompat.startForegroundService(context, intent);
            } else {
                context.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to sync floating bubble service: " + e.getMessage());
        }
    }

    private boolean hasOverlayPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this);
    }

    private void showOrEnsureFloatingController(boolean recording, boolean resetHidden) {
        if (!hasOverlayPermission()) return;
        if (floatingController == null) {
            floatingController = new FloatingController(this);
        }
        floatingController.setRecordingState(recording);
        if (resetHidden) {
            isBubbleHidden = false;
        }
        if (isBubbleHidden) {
            floatingController.hide();
            return;
        }
        floatingController.show();
    }

    private void dismissFloatingController() {
        if (floatingController != null) {
            floatingController.dismiss();
            floatingController = null;
        }
        isBubbleHidden = false;
    }

    private void startStandbyForeground(Notification notification) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(NOTIFICATION_ID);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            int type = resolveStandbyForegroundServiceTypes(this, isStandbyFacecamArmed());
            try {
                startForeground(IDLE_NOTIFICATION_ID, notification, type);
            } catch (RuntimeException e) {
                if (type == ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) throw e;
                Log.w(TAG, "Standby camera access denied: " + e.getMessage());
                startForeground(IDLE_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            }
        } else {
            startForeground(IDLE_NOTIFICATION_ID, notification);
        }
    }

    // Android 14+ blocks background camera use unless the service type includes it
    @androidx.annotation.VisibleForTesting
    static int resolveStandbyForegroundServiceTypes(Context context, boolean facecamArmed) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return 0;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (facecamArmed && hasCameraPermission(context)) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        }
        return type;
    }

    private static boolean hasCameraPermission(Context context) {
        return androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean isStandbyFacecamArmed() {
        return floatingController != null && !isBubbleHidden
                && new SettingsManager(this).isCameraOverlayEnabled()
                && hasOverlayPermission() && hasCameraPermission(this);
    }

    private boolean isScreenOnAndUnlocked() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        return (pm == null || pm.isInteractive()) && (km == null || !km.isKeyguardLocked());
    }

    // Facecam stays visible in standby while enabled, except when screen is off
    private void syncStandbyFacecam() {
        if (isRecording || recordingSession != null || pendingStartRunnable != null) return;
        if (isStandbyFacecamArmed() && isScreenOnAndUnlocked()) {
            CameraOverlayController.getInstance(this).show();
        } else if (CameraOverlayController.isOverlayShowing()) {
            CameraOverlayController.getInstance(this).dismiss();
        }
    }

    public void setFacecamEnabled(boolean enabled) {
        new SettingsManager(this).setCameraOverlayEnabled(enabled);
        if (isRecording || recordingSession != null || pendingStartRunnable != null) {
            if (enabled && hasOverlayPermission() && hasCameraPermission(this)) {
                CameraOverlayController.getInstance(this).show();
            } else {
                CameraOverlayController.getInstance(this).dismiss();
            }
        } else {
            if (floatingController != null) {
                createNotificationChannels();
                startStandbyForeground(createStandbyNotification());
            }
            syncStandbyFacecam();
        }
        updateCameraState();
        ControlCenterWidgetProvider.updateAllWidgets(this);
    }

    private void registerStandbyScreenReceiver() {
        standbyScreenReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                syncStandbyFacecam();
            }
        };
        android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(standbyScreenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(standbyScreenReceiver, filter);
            }
        } catch (Exception e) {
            Log.w(TAG, "Standby screen receiver registration skipped: " + e.getMessage());
            standbyScreenReceiver = null;
        }
    }

    @androidx.annotation.VisibleForTesting
    static int resolveRecordingForegroundServiceTypes(Context context, int audioSource) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return 0;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Include SYS (2) so live mid-recording mic unmute has microphone FGS capability on A14+
            if ((audioSource == 1 || audioSource == 2 || audioSource == 3)
                    && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        }
        return type;
    }

    private void startRecordingForeground(Notification notification) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(IDLE_NOTIFICATION_ID);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            SettingsManager settings = new SettingsManager(this);
            int type = resolveRecordingForegroundServiceTypes(this, settings.getAudioSource());
            startForeground(NOTIFICATION_ID, notification, type);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, notification);
        }
    }

    private void syncStandbyOrActiveBubble(boolean restoreDismissed) {
        if (pendingStartRunnable != null) return;
        SettingsManager settings = new SettingsManager(this);
        boolean enabled = settings.isFloatingControlEnabled() && hasOverlayPermission();
        if (isRecording) {
            if (enabled) {
                boolean shouldUnhide = restoreDismissed
                        && settings.getBubbleRecordingMode() != SettingsManager.BUBBLE_REC_AUTO_HIDE;
                showOrEnsureFloatingController(true, shouldUnhide);
            } else {
                dismissFloatingController();
            }
            if (recordingSession != null) {
                updateNotificationPaused(recordingSession.isPaused());
            }
            return;
        }

        if (enabled) {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
            showOrEnsureFloatingController(false, true);
            if (isStandbyFacecamArmed() && !CameraOverlayController.isOverlayShowing()) {
                startStandbyForeground(createStandbyNotification());
            }
            syncStandbyFacecam();
        } else {
            dismissFloatingController();
            stopStandby();
        }
    }

    private void finishSessionToStandbyOrStop() {
        SettingsManager settings = new SettingsManager(this);
        if (settings.isFloatingControlEnabled() && hasOverlayPermission()) {
            if (floatingController != null) {
                floatingController.dismissBrushQuietly();
                floatingController.collapse();
            }
            showOrEnsureFloatingController(false, true);
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
            syncStandbyFacecam();
        } else {
            if (CameraOverlayController.isOverlayShowing()) {
                CameraOverlayController.getInstance(this).dismiss();
            }
            dismissFloatingController();
            stopStandby();
            if (isTaskRemovedFromRecents || !MainActivity.isActivityVisible()) {
                MainActivity.finishIfOpen();
            }
        }
    }

    // No-user-action keeps YouTube and PiP apps fullscreen during capture consent
    public void requestStartRecording() {
        Intent intent = new Intent(this, RequestCaptureActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NO_ANIMATION
                | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
        startActivity(intent);
    }

    public void openMainApp() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(intent);
    }

    public void dismissBubble() {
        if (floatingController != null) {
            floatingController.dismiss();
            floatingController = null;
        }
        if (isRecording || pendingStartRunnable != null) {
            isBubbleHidden = true;
            updateNotificationPaused(isPaused());
            return;
        }
        isBubbleHidden = false;
        stopStandby();
    }

    public static void setProjectionData(int code, Intent data) {
        resultCode = code;
        projectionData = data;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        registerStandbyScreenReceiver();
        RecordingRecoveryHelper.recoverIfNeeded(this);
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        latestStartId = startId;
        String action = intent != null ? intent.getAction() : null;
        Log.d(TAG, "onStartCommand: Action = " + action);

        if (ACTION_START.equals(action)) {
            createNotificationChannels();
            Notification notification = createNotification();
            try {
                startRecordingForeground(notification);
                startRecording(intent);
            } catch (Exception e) {
                Log.e(TAG, "Failed to start foreground service", e);
                finishSessionToStandbyOrStop();
            }
        } else if (ACTION_SYNC_BUBBLE.equals(action)) {
            boolean restoreDismissed = intent.getBooleanExtra(EXTRA_RESTORE_DISMISSED, false);
            syncStandbyOrActiveBubble(restoreDismissed);
        } else if (ACTION_DISABLE_BUBBLE.equals(action)) {
            new SettingsManager(this).setFloatingControlEnabled(false);
            ControlCenterWidgetProvider.updateAllWidgets(this);
            syncStandbyOrActiveBubble(false);
        } else if (ACTION_STOP.equals(action)) {
            stopRecording();
        } else if (ACTION_PAUSE.equals(action)) {
            pauseRecording();
        } else if (ACTION_RESUME.equals(action)) {
            resumeRecording();
        } else if (ACTION_TOGGLE_BUBBLE.equals(action)) {
            toggleBubbleVisibility();
        } else if (ACTION_DELETE.equals(action)) {
            String deleteUriStr = intent.getStringExtra("delete_uri");
            String deletePath = intent.getStringExtra("delete_path");
            deleteRecordingFile(deleteUriStr, deletePath);
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null) {
                manager.cancel(SAVED_NOTIFICATION_ID);
            }
            if (!isRecording && (!new SettingsManager(this).isFloatingControlEnabled() || !hasOverlayPermission() || floatingController == null)) {
                stopStandby();
            }
        } else {
            stopIdleServiceIfNoStandby();
        }

        // After a crash Android restarts us with no intent: onCreate recovers the video, then we stop
        boolean sessionActive = isRecording || recordingSession != null || pendingStartRunnable != null;
        return sessionActive ? START_STICKY : START_NOT_STICKY;
    }

    private void stopStandby() {
        completePendingForegroundStart();
        stopForeground(true);
        stopSelf(latestStartId);
    }

    // Android crashes the app when a service stops before its requested foreground start
    private void completePendingForegroundStart() {
        if (getForegroundServiceType() != ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE) return;
        try {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
        } catch (RuntimeException e) {
            Log.w(TAG, "No foreground start to complete: " + e.getMessage());
        }
    }

    private void stopIdleServiceIfNoStandby() {
        if (isRecording || recordingSession != null) return;
        SettingsManager settings = new SettingsManager(this);
        if (settings.isFloatingControlEnabled() && hasOverlayPermission() && floatingController != null) {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
        } else {
            dismissFloatingController();
            stopStandby();
        }
    }

    private void toggleBubbleVisibility() {
        if (!isRecording && recordingSession == null) {
            SettingsManager settings = new SettingsManager(this);
            if (!settings.isFloatingControlEnabled() || !hasOverlayPermission()) {
                stopIdleServiceIfNoStandby();
                return;
            }
        }
        if (floatingController == null) {
            if (!hasOverlayPermission()) {
                Log.w(TAG, "Cannot show floating control: overlay permission not granted");
                return;
            }
            showOrEnsureFloatingController(isRecording, true);
        } else {
            isBubbleHidden = !isBubbleHidden;
            if (isBubbleHidden) {
                floatingController.hide();
            } else {
                floatingController.setRecordingState(isRecording);
                floatingController.show();
            }
        }
        if (isRecording) {
            updateNotificationPaused(recordingSession != null && recordingSession.isPaused());
        } else {
            createNotificationChannels();
            startStandbyForeground(createStandbyNotification());
            syncStandbyFacecam();
        }
    }

    private void dismissCountdownOverlay() {
        if (countdownTickRunnable != null) {
            mainHandler.removeCallbacks(countdownTickRunnable);
            countdownTickRunnable = null;
        }
        if (countdownOverlayView != null) {
            try {
                android.view.WindowManager wm = (android.view.WindowManager) getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    wm.removeViewImmediate(countdownOverlayView);
                }
            } catch (Exception ignored) {}
            countdownOverlayView = null;
        }
    }

    private void showCountdownOverlayNumber(int secondsLeft) {
        if (!hasOverlayPermission()) return;
        android.view.WindowManager wm = (android.view.WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        if (countdownOverlayView == null) {
            android.widget.TextView tv = new android.widget.TextView(this);
            int accent = GlassStyleHelper.getActiveAccentColor(this);
            int sizePx = Math.round(92f * getResources().getDisplayMetrics().density);
            tv.setGravity(android.view.Gravity.CENTER);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 44f);
            tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            tv.setTextColor(accent);
            tv.setBackground(GlassStyleHelper.createThemedOverlayDrawable(this, 46f, accent));
            tv.setMinimumWidth(sizePx);
            tv.setMinimumHeight(sizePx);
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : android.view.WindowManager.LayoutParams.TYPE_PHONE;
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    type,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.CENTER;
            try {
                wm.addView(tv, lp);
                countdownOverlayView = tv;
            } catch (Exception e) {
                Log.w(TAG, "Unable to show countdown overlay: " + e.getMessage());
                return;
            }
        }
        countdownOverlayView.setText(String.valueOf(secondsLeft));
    }

    private void registerRecordingGuards() {
        mainHandler.removeCallbacks(storageGuardRunnable);
        mainHandler.postDelayed(storageGuardRunnable, STORAGE_CHECK_INTERVAL_MS);

        if (screenOffReceiver == null) {
            screenOffReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (Intent.ACTION_SCREEN_OFF.equals(intent != null ? intent.getAction() : null)
                            && isRecording && recordingSession != null
                            && new SettingsManager(RecorderService.this).isStopOnScreenOff()) {
                        Log.i(TAG, "Screen turned off; auto-saving recording");
                        stopRecording(R.string.notif_screen_off_saved_title);
                    }
                }
            };
            try {
                android.content.IntentFilter filter = new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(screenOffReceiver, filter);
                }
            } catch (Exception e) {
                Log.w(TAG, "Screen-off receiver registration skipped: " + e.getMessage());
                screenOffReceiver = null;
            }
        }

        baselineVideoBitrateBps = recordingSession != null ? recordingSession.getActiveBitrate() : 0;
        activeThermalScalePct = 100;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener == null && baselineVideoBitrateBps > 0) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                android.os.PowerManager.OnThermalStatusChangedListener listener = status -> mainHandler.post(() -> {
                    if (!isRecording || recordingSession == null || baselineVideoBitrateBps <= 0) return;
                    int targetPct = 100;
                    int targetBps = baselineVideoBitrateBps;
                    if (status >= android.os.PowerManager.THERMAL_STATUS_CRITICAL) {
                        targetPct = 50;
                        targetBps = Math.max(1_500_000, baselineVideoBitrateBps / 2);
                    } else if (status == android.os.PowerManager.THERMAL_STATUS_SEVERE) {
                        targetPct = 70;
                        targetBps = Math.max(2_000_000, (int) (baselineVideoBitrateBps * 0.7f));
                    } else if (status > android.os.PowerManager.THERMAL_STATUS_MODERATE) {
                        return;
                    }
                    if (targetPct != activeThermalScalePct) {
                        if (recordingSession.setVideoBitrate(targetBps)) {
                            activeThermalScalePct = targetPct;
                            Log.i(TAG, "Thermal status=" + status + " -> video bitrate " + targetPct + "% (" + targetBps + " bps)");
                        }
                    }
                });
                try {
                    pm.addThermalStatusListener(listener);
                    thermalListener = listener;
                } catch (Exception e) {
                    Log.w(TAG, "Thermal listener registration skipped: " + e.getMessage());
                }
            }
        }
    }

    private void unregisterRecordingGuards() {
        mainHandler.removeCallbacks(storageGuardRunnable);
        if (screenOffReceiver != null) {
            try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) {}
            screenOffReceiver = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener != null) {
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    pm.removeThermalStatusListener((android.os.PowerManager.OnThermalStatusChangedListener) thermalListener);
                }
            } catch (Exception ignored) {}
            thermalListener = null;
        }
        baselineVideoBitrateBps = 0;
        activeThermalScalePct = 100;
    }

    private void cancelPendingStart() {
        dismissCountdownOverlay();
        if (pendingStartRunnable != null) {
            mainHandler.removeCallbacks(pendingStartRunnable);
            pendingStartRunnable = null;
        }
        if (pendingProjection != null) {
            if (pendingProjectionCallback != null) {
                try { pendingProjection.unregisterCallback(pendingProjectionCallback); } catch (Exception ignored) {}
                pendingProjectionCallback = null;
            }
            try { pendingProjection.stop(); } catch (Exception ignored) {}
            pendingProjection = null;
        }
    }

    private void startRecording(Intent intent) {
        if (isRecording || pendingStartRunnable != null) return;

        if (RecordingStorageHelper.getAvailableStorageBytes(this) < MIN_START_FREE_BYTES) {
            Log.w(TAG, "Insufficient free storage to start recording");
            android.widget.Toast.makeText(this, R.string.toast_low_storage_start, android.widget.Toast.LENGTH_LONG).show();
            finishSessionToStandbyOrStop();
            return;
        }

        if (recordingSession != null) {
            Log.w(TAG, "Releasing a leftover session before starting a new one");
            recordingSession.stop();
            recordingSession = null;
        }

        int currentResultCode = intent != null ? intent.getIntExtra(EXTRA_RESULT_CODE, resultCode) : resultCode;
        Intent currentData = intent != null ? intent.getParcelableExtra(EXTRA_DATA) : null;
        if (currentData == null) currentData = projectionData;
        resultCode = 0;
        projectionData = null;

        Log.d(TAG, "Acquiring MediaProjection with ResultCode=" + currentResultCode);
        android.media.projection.MediaProjectionManager projectionManager = (android.media.projection.MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        android.media.projection.MediaProjection mediaProjection = projectionManager != null
                ? projectionManager.getMediaProjection(currentResultCode, currentData)
                : null;

        if (mediaProjection == null) {
            Log.e(TAG, "MediaProjection unavailable, aborting");
            finishSessionToStandbyOrStop();
            return;
        }

        if (CropAreaOverlayController.isAnyOverlayShowing()) {
            CropAreaOverlayController.getInstance(this).dismiss();
        }
        SettingsManager preSettings = new SettingsManager(this);
        if (floatingController != null) {
            floatingController.collapse();
            int recBubbleMode = preSettings.getBubbleRecordingMode();
            if (recBubbleMode == SettingsManager.BUBBLE_REC_AUTO_HIDE) {
                isBubbleHidden = true;
                floatingController.hide();
            } else if (recBubbleMode == SettingsManager.BUBBLE_REC_INVISIBLE_TAP) {
                floatingController.setRecordingState(true);
            }
        }
        int overrideResolution = intent != null ? intent.getIntExtra(EXTRA_OVERRIDE_RESOLUTION, -1) : -1;
        pendingProjection = mediaProjection;
        pendingProjectionCallback = new android.media.projection.MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (pendingProjection == mediaProjection) {
                    Log.i(TAG, "MediaProjection stopped during start settle delay");
                    cancelPendingStart();
                    finishSessionToStandbyOrStop();
                }
            }
        };
        mediaProjection.registerCallback(pendingProjectionCallback, mainHandler);

        // Wait for consent dialog and shade collapse (plus optional countdown) before frame 0
        pendingStartRunnable = () -> {
            dismissCountdownOverlay();
            android.media.projection.MediaProjection readyProjection = pendingProjection;
            android.media.projection.MediaProjection.Callback readyCb = pendingProjectionCallback;
            pendingStartRunnable = null;
            pendingProjection = null;
            pendingProjectionCallback = null;
            if (readyProjection == null) {
                finishSessionToStandbyOrStop();
                return;
            }
            if (readyCb != null) {
                try { readyProjection.unregisterCallback(readyCb); } catch (Exception ignored) {}
            }
            beginRecordingSession(readyProjection, overrideResolution);
        };
        int countdownSec = preSettings.getCountdownSeconds();
        if (countdownSec > 0) {
            final int[] remaining = {countdownSec};
            countdownTickRunnable = new Runnable() {
                @Override
                public void run() {
                    if (pendingStartRunnable == null) {
                        dismissCountdownOverlay();
                        return;
                    }
                    if (remaining[0] <= 0) {
                        dismissCountdownOverlay();
                        mainHandler.postDelayed(pendingStartRunnable, 150L);
                        return;
                    }
                    showCountdownOverlayNumber(remaining[0]);
                    remaining[0]--;
                    mainHandler.postDelayed(this, 1000L);
                }
            };
            mainHandler.postDelayed(countdownTickRunnable, CAPTURE_START_SETTLE_DELAY_MS);
        } else {
            mainHandler.postDelayed(pendingStartRunnable, CAPTURE_START_SETTLE_DELAY_MS);
        }
    }

    private void beginRecordingSession(android.media.projection.MediaProjection mediaProjection, int overrideResolution) {
        Log.i(TAG, "Starting recording session...");
        SettingsManager settings = new SettingsManager(this);
        activeSessionAudioSource = settings.getAudioSource();
        recordingSession = new RecordingSession(this, mediaProjection, settings);
        if (overrideResolution != -1) {
            recordingSession.setResolutionOverride(overrideResolution);
        }
        recordingSession.setListener(() -> {
            Log.i(TAG, "Listener: System stopped projection. Terminating service...");
            stopRecording();
        });
        try {
            recordingSession.start();
            acquireWakeLock();
            if (settings.isShowTouchesEnabled()) {
                ShowTouchesHelper.enableForRecording(this);
            }
            isRecording = true;
            isTaskRemovedFromRecents = false;
            registerRecordingGuards();
            boolean autoHideBubble = settings.getBubbleRecordingMode() == SettingsManager.BUBBLE_REC_AUTO_HIDE;
            isBubbleHidden = autoHideBubble;
            notifyStateChanged();

            if (settings.isFloatingControlEnabled() && hasOverlayPermission()) {
                showOrEnsureFloatingController(true, !autoHideBubble);
                if (autoHideBubble) {
                    updateNotificationPaused(false);
                }
            } else {
                dismissFloatingController();
            }

            if (settings.isCameraOverlayEnabled()) {
                if (hasOverlayPermission()) {
                    if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        CameraOverlayController.getInstance(this).show();
                    }
                }
            }

            if (settings.isStatsOverlayEnabled() && hasOverlayPermission()) {
                StatsOverlayController.getInstance(this).show();
            }

            if (settings.getCaptureMode() == SettingsManager.CAPTURE_MODE_CUSTOM_AREA && hasOverlayPermission()) {
                CropAreaOverlayController.getInstance(this).showLiveFrame();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error in startRecording", e);
            if (recordingSession != null) {
                recordingSession.stop();
                recordingSession = null;
            }
            if (isRecording) {
                isRecording = false;
                notifyStateChanged();
            }
            activeSessionAudioSource = -1;
            unregisterRecordingGuards();
            ShowTouchesHelper.restoreAfterRecording(this);
            releaseWakeLock();
            finishSessionToStandbyOrStop();
        }
    }

    private void stopRecording() {
        stopRecording(R.string.notification_saved_title);
    }

    private void stopRecording(int savedTitleRes) {
        if (pendingStartRunnable != null || pendingProjection != null) {
            cancelPendingStart();
            if (!isRecording && recordingSession == null) {
                finishSessionToStandbyOrStop();
                return;
            }
        }
        if (!isRecording && recordingSession == null) {
            stopIdleServiceIfNoStandby();
            return;
        }
        Log.i(TAG, "Stopping recording service...");
        unregisterRecordingGuards();

        // Facecam closes with the recording and stays off until tapped on again
        setFacecamEnabled(false);
        if (StatsOverlayController.isOverlayShowing()) {
            StatsOverlayController.getInstance(this).dismiss();
        }
        if (CropAreaOverlayController.isAnyOverlayShowing()) {
            CropAreaOverlayController.getInstance(this).dismiss();
        }

        if (recordingSession != null) {
            String saveDisplayPath = recordingSession.getEffectiveSaveDisplayPath();
            recordingSession.stop();
            // Read output pointers after stop() so deleted empty files skip notification
            String lastPath = recordingSession.getOutputFilePath();
            Uri lastUri = recordingSession.getOutputUri();
            recordingSession = null;

            if (lastPath != null || lastUri != null) {
                showSavedNotification(lastPath, lastUri, saveDisplayPath, savedTitleRes);
            }
        }

        isRecording = false;
        ShowTouchesHelper.restoreAfterRecording(this);
        activeSessionAudioSource = -1;
        notifyStateChanged();
        releaseWakeLock();
        finishSessionToStandbyOrStop();
    }

    public boolean isPaused() {
        return recordingSession != null && recordingSession.isPaused();
    }

    public long getActiveRecordingDurationMs() {
        return recordingSession != null ? recordingSession.getActiveDurationMs() : 0;
    }

    public long getWrittenVideoFrames() {
        return recordingSession != null ? recordingSession.getWrittenVideoFrames() : -1L;
    }

    public long getNativeSessionHandle() {
        return recordingSession != null ? recordingSession.getNativeSessionHandle() : 0L;
    }

    public void takeScreenshot(Runnable onCompleted) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            RecorderAccessibilityService serviceInstance = RecorderAccessibilityService.getInstance();
            if (serviceInstance != null) {
                boolean success = serviceInstance.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
                if (success) {
                    Log.i(TAG, "System screenshot triggered via accessibility service");
                } else {
                    Log.e(TAG, "Failed to trigger system screenshot via accessibility service");
                }
                if (onCompleted != null) onCompleted.run();
            } else {
                mainHandler.post(() -> {
                    try {
                        Intent intent = new Intent(this, RequestCaptureActivity.class);
                        intent.setAction(RequestCaptureActivity.ACTION_ACCESSIBILITY_DISCLOSURE);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        startActivity(intent);
                    } catch (Exception e) {
                        Log.e(TAG, "Could not launch accessibility disclosure", e);
                    }
                });
                if (onCompleted != null) onCompleted.run();
            }
        } else {
            if (recordingSession != null) {
                recordingSession.takeScreenshot(onCompleted);
            } else {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        android.widget.Toast.makeText(this, R.string.toast_screenshot_needs_recording, android.widget.Toast.LENGTH_SHORT).show());
                if (onCompleted != null) onCompleted.run();
            }
        }
    }

    public boolean isMicMuted() {
        return recordingSession != null ? recordingSession.isMicMuted() : true;
    }

    public void setMicMuted(boolean muted) {
        if (recordingSession != null) {
            recordingSession.setMicMuted(muted);
        }
        if (floatingController != null) {
            floatingController.updateMicState();
        }
    }

    public void updateCameraState() {
        if (floatingController != null) {
            floatingController.updateCameraState();
        }
    }

    public FloatingController getFloatingController() {
        return floatingController;
    }

    public static int getActiveSessionAudioSource() {
        RecorderService instance = activeInstance;
        return instance != null ? instance.activeSessionAudioSource : -1;
    }

    public boolean isAudioSourceSystem() {
        int source = activeSessionAudioSource != -1 ? activeSessionAudioSource : new SettingsManager(this).getAudioSource();
        return source == 2 || source == 3;
    }

    public void pauseRecording() {
        if (recordingSession != null) {
            recordingSession.pause();
            updateNotificationPaused(true);
            if (floatingController != null) {
                floatingController.updatePauseState(true);
            }
        } else {
            stopIdleServiceIfNoStandby();
        }
    }

    public void resumeRecording() {
        if (recordingSession != null) {
            recordingSession.resume();
            updateNotificationPaused(false);
            if (floatingController != null) {
                floatingController.updatePauseState(false);
            }
        } else {
            stopIdleServiceIfNoStandby();
        }
    }

    public void stopRecordingExternally() {
        stopRecording();
    }

    private void updateNotificationPaused(boolean paused) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            Notification notification = createActiveNotification(paused);
            manager.notify(NOTIFICATION_ID, notification);
        }
    }

    private void showSavedNotification(String path, Uri uri, String saveDisplayPath, int titleRes) {
        String resolvedDir = (saveDisplayPath != null && !saveDisplayPath.isEmpty())
                ? saveDisplayPath
                : new SettingsManager(this).getSaveDirectoryDisplayPath();
        String text = RecordingStorageHelper.formatNotificationSavedText(this, resolvedDir);
        postSavedRecordingNotification(this, path, uri, getString(titleRes), text);
    }

    // Shared saved/low-memory/recovered notification with video preview thumbnail
    static void postSavedRecordingNotification(
            Context ctx,
            String path,
            Uri uri,
            String title,
            String contentText) {
        NotificationManager manager = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel savedChannel = new NotificationChannel(
                    SAVED_CHANNEL_ID,
                    ctx.getString(R.string.channel_recording_saved),
                    NotificationManager.IMPORTANCE_HIGH);
            manager.createNotificationChannel(savedChannel);
        }

        Intent openIntent = new Intent(Intent.ACTION_VIEW);
        Bitmap thumbnail = null;

        try {
            if (uri != null) {
                openIntent.setDataAndType(uri, "video/mp4");
                openIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        thumbnail = ctx.getContentResolver().loadThumbnail(uri, new android.util.Size(512, 384), null);
                    } catch (Exception e) {
                        android.media.MediaMetadataRetriever retriever = new android.media.MediaMetadataRetriever();
                        try {
                            retriever.setDataSource(ctx, uri);
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                                thumbnail = retriever.getScaledFrameAtTime(
                                        -1L,
                                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                        512,
                                        384);
                            } else {
                                Bitmap rawFrame = retriever.getFrameAtTime();
                                if (rawFrame != null) {
                                    thumbnail = ThumbnailUtils.extractThumbnail(
                                            rawFrame, 512, 384, ThumbnailUtils.OPTIONS_RECYCLE_INPUT);
                                }
                            }
                        } catch (Exception ignored) {
                            Log.w(TAG, "Thumbnail generation skipped (video likely too short or empty).");
                        } finally {
                            try { retriever.release(); } catch (Exception ignored) {}
                        }
                    }
                }
            } else if (path != null) {
                File file = new File(path);
                Uri fileUri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".provider", file);
                openIntent.setDataAndType(fileUri, "video/mp4");
                openIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                thumbnail = ThumbnailUtils.createVideoThumbnail(path, MediaStore.Video.Thumbnails.MINI_KIND);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to attach thumbnail to notification: " + e.getMessage());
        }

        PendingIntent pendingIntent = PendingIntent.getActivity(
                ctx, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent deleteIntent = new Intent(ctx, NotificationActionReceiver.class);
        deleteIntent.setAction(NotificationActionReceiver.ACTION_DELETE_RECORDING);
        if (uri != null) {
            deleteIntent.putExtra(NotificationActionReceiver.EXTRA_DELETE_URI, uri.toString());
        }
        if (path != null) {
            deleteIntent.putExtra(NotificationActionReceiver.EXTRA_DELETE_PATH, path);
        }
        PendingIntent deletePendingIntent = PendingIntent.getBroadcast(
                ctx,
                6,
                deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(ctx, SAVED_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_record)
                .setContentTitle(title)
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(0, ctx.getString(R.string.notification_action_delete), deletePendingIntent);

        if (thumbnail != null) {
            builder.setLargeIcon(thumbnail);
            builder.setStyle(new NotificationCompat.BigPictureStyle()
                    .bigPicture(thumbnail)
                    .bigLargeIcon(null));
        }

        try {
            manager.notify(SAVED_NOTIFICATION_ID, builder.build());
        } finally {
            if (thumbnail != null && !thumbnail.isRecycled()) {
                thumbnail.recycle();
            }
        }
    }

    private void deleteRecordingFile(String uriStr, String path) {
        try {
            Uri uri = (uriStr != null && !uriStr.isEmpty()) ? Uri.parse(uriStr) : null;
            boolean deleted = RecordingStorageHelper.deleteOutput(this, uri, path);
            Log.i(TAG, "Delete recording result=" + deleted + ", uri=" + uriStr + ", path=" + path);
            if (deleted) {
                mainHandler.post(() -> {
                    android.widget.Toast.makeText(getApplicationContext(), R.string.toast_recording_deleted, android.widget.Toast.LENGTH_SHORT).show();
                });
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to delete recording file", e);
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            
            NotificationChannel serviceChannel = new NotificationChannel(CHANNEL_ID, getString(R.string.channel_recorder_service), NotificationManager.IMPORTANCE_DEFAULT);
            manager.createNotificationChannel(serviceChannel);
            
            NotificationChannel savedChannel = new NotificationChannel(SAVED_CHANNEL_ID, getString(R.string.channel_recording_saved), NotificationManager.IMPORTANCE_HIGH);
            manager.createNotificationChannel(savedChannel);

            // Versioned MIN secret channel keeps idle bubble off lock screen
            NotificationChannel idleChannel = new NotificationChannel(IDLE_CHANNEL_ID, getString(R.string.channel_floating_controls), NotificationManager.IMPORTANCE_MIN);
            idleChannel.setShowBadge(false);
            idleChannel.setSound(null, null);
            idleChannel.enableVibration(false);
            idleChannel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
            manager.createNotificationChannel(idleChannel);
            manager.deleteNotificationChannel("bubble_channel");
        }
    }

    private Notification createNotification() {
        return createActiveNotification(false);
    }

    private Notification createStandbyNotification() {
        Intent appIntent = new Intent(this, MainActivity.class);
        appIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent appPendingIntent = PendingIntent.getActivity(
            this,
            5,
            appIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent recIntent = new Intent(this, RequestCaptureActivity.class);
        recIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        PendingIntent recPendingIntent = PendingIntent.getActivity(
            this,
            3,
            recIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent offIntent = new Intent(this, RecorderService.class);
        offIntent.setAction(ACTION_DISABLE_BUBBLE);
        PendingIntent offPendingIntent = PendingIntent.getService(
            this,
            4,
            offIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new NotificationCompat.Builder(this, IDLE_CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_idle_title))
            .setSmallIcon(R.drawable.ic_record)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(appPendingIntent)
            .addAction(0, getString(R.string.start_recording), recPendingIntent)
            .addAction(0, getString(R.string.notification_action_off), offPendingIntent)
            .build();
    }

    private Notification createActiveNotification(boolean paused) {
        Intent stopIntent = new Intent(this, RecorderService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        Intent pauseIntent = new Intent(this, RecorderService.class);
        pauseIntent.setAction(paused ? ACTION_RESUME : ACTION_PAUSE);
        PendingIntent pausePendingIntent = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        SettingsManager settings = new SettingsManager(this);
        boolean enabledInSettings = settings.isFloatingControlEnabled();

        Intent bubbleIntent = new Intent(this, RecorderService.class);
        bubbleIntent.setAction(ACTION_TOGGLE_BUBBLE);
        PendingIntent bubblePendingIntent = PendingIntent.getService(
            this,
            2,
            bubbleIntent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        String title = paused ? getString(R.string.notification_paused_title) : getString(R.string.notification_active_title);
        String actionLabel = paused ? getString(R.string.notification_action_resume) : getString(R.string.notification_action_pause);

        String bubbleLabel;
        if (enabledInSettings) {
            bubbleLabel = isBubbleHidden ? getString(R.string.notification_action_show) : getString(R.string.notification_action_hide);
        } else {
            boolean isCurrentlyActive = (floatingController != null && !isBubbleHidden);
            bubbleLabel = isCurrentlyActive ? getString(R.string.notification_action_off) : getString(R.string.notification_action_bubble);
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(R.drawable.ic_record)
            .setOngoing(true)
            .setDeleteIntent(stopPendingIntent)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, actionLabel, pausePendingIntent)
            .addAction(0, getString(R.string.stop_recording), stopPendingIntent)
            .addAction(0, bubbleLabel, bubblePendingIntent)
            .build();
    }

    @Override
    public void onDestroy() {
        cancelPendingStart();
        unregisterRecordingGuards();
        if (standbyScreenReceiver != null) {
            try { unregisterReceiver(standbyScreenReceiver); } catch (Exception ignored) {}
            standbyScreenReceiver = null;
        }
        activeInstance = null;
        mainHandler.removeCallbacksAndMessages(null);
        projectionData = null;
        resultCode = 0;
        if (floatingController != null) {
            floatingController.dismiss();
            floatingController = null;
        }
        if (CameraOverlayController.isOverlayShowing()) {
            CameraOverlayController.getInstance(this).dismiss();
        }
        if (StatsOverlayController.isOverlayShowing()) {
            StatsOverlayController.getInstance(this).dismiss();
        }
        if (CropAreaOverlayController.isAnyOverlayShowing()) {
            CropAreaOverlayController.getInstance(this).dismiss();
        }
        if (recordingSession != null) {
            recordingSession.stop();
            recordingSession = null;
        }
        if (isRecording) {
            isRecording = false;
            notifyStateChanged();
        }
        ShowTouchesHelper.restoreAfterRecording(this);
        activeSessionAudioSource = -1;
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (floatingController != null) {
            floatingController.onConfigurationChanged();
        }
        if (StatsOverlayController.isOverlayShowing()) {
            StatsOverlayController.getInstance(this).onConfigurationChanged();
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.d(TAG, "onTaskRemoved: Task removed from Recents.");
        if (isRecording || pendingStartRunnable != null) {
            isTaskRemovedFromRecents = true;
            Log.i(TAG, "onTaskRemoved: App swiped from Recents while recording.");
        } else if (new SettingsManager(this).isFloatingControlEnabled() && hasOverlayPermission() && floatingController != null) {
            Log.i(TAG, "onTaskRemoved: Keeping standby floating bubble active.");
        } else {
            Log.i(TAG, "onTaskRemoved: Not recording, stopping service.");
            stopStandby();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Only save on true critical RAM pressure (never on UI_HIDDEN=20)
        if ((level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                || level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                && isRecording && recordingSession != null) {
            Log.w(TAG, "Critical memory pressure (level=" + level + "); auto-saving recording");
            stopRecording(R.string.notif_low_memory_saved_title);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (isRecording && recordingSession != null) {
            Log.w(TAG, "System onLowMemory(); auto-saving recording");
            stopRecording(R.string.notif_low_memory_saved_title);
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) { return null; }
}
