package com.zygisk_enc.RecorderX;

import android.app.AppOpsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import androidx.annotation.VisibleForTesting;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import rikka.shizuku.Shizuku;

public final class ShizukuHelper {
    private static final String TAG = "RecorderX_Shizuku";
    private static final String SERVICE_TAG = "recorderx_shizuku";
    private static final int REQUEST_CODE = 4170;
    private static final String OP_PROJECT_MEDIA = "android:project_media";

    public interface StatusListener {
        void onShizukuStatusChanged();
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final AtomicInteger PENDING_PROJECT_MEDIA_SYNCS = new AtomicInteger();
    private static final Set<StatusListener> LISTENERS = new CopyOnWriteArraySet<>();

    private static volatile IShizukuShellService shellService;
    private static volatile boolean listenersRegistered = false;
    private static volatile boolean isBinding = false;
    private static volatile CountDownLatch bindLatch;
    private static Context appContext;

    private static final Shizuku.OnBinderReceivedListener BINDER_RECEIVED_LISTENER = () -> {
        Log.i(TAG, "Shizuku binder received");
        if (appContext != null) {
            autoEnableIfPermitted(appContext);
        }
        notifyListeners();
    };

    private static final Shizuku.OnBinderDeadListener BINDER_DEAD_LISTENER = () -> {
        Log.w(TAG, "Shizuku binder dead");
        synchronized (LOCK) {
            shellService = null;
            isBinding = false;
            releaseLatchLocked();
        }
        notifyListeners();
    };

    private static final Shizuku.OnRequestPermissionResultListener PERMISSION_LISTENER = (requestCode, grantResult) -> {
        if (requestCode != REQUEST_CODE) return;
        boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
        Log.i(TAG, "Shizuku permission result: granted=" + granted);
        if (granted && appContext != null) {
            SettingsManager sm = new SettingsManager(appContext);
            sm.setShizukuDisconnectedByUser(false);
            sm.setShizukuEnabled(true);
            ensureBound(appContext);
            grantElevatedPermissionsAsync(appContext);
        }
        notifyListeners();
    };

    private static final ServiceConnection SERVICE_CONNECTION = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            boolean connected = false;
            synchronized (LOCK) {
                if (binder != null && binder.pingBinder()) {
                    shellService = IShizukuShellService.Stub.asInterface(binder);
                    connected = true;
                    Log.i(TAG, "Shizuku user service connected");
                } else {
                    shellService = null;
                }
                isBinding = false;
                releaseLatchLocked();
            }
            if (connected && appContext != null && new SettingsManager(appContext).isShizukuEnabled()) {
                grantElevatedPermissionsAsync(appContext);
            }
            notifyListeners();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (LOCK) {
                shellService = null;
                isBinding = false;
                releaseLatchLocked();
            }
            Log.i(TAG, "Shizuku user service disconnected");
            notifyListeners();
        }
    };

    private ShizukuHelper() {
    }

    public static void init(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        if (listenersRegistered) return;
        synchronized (LOCK) {
            if (listenersRegistered) return;
            // Set first: the sticky listener runs at once and calls init again
            listenersRegistered = true;
            try {
                Shizuku.addBinderReceivedListenerSticky(BINDER_RECEIVED_LISTENER);
                Shizuku.addBinderDeadListener(BINDER_DEAD_LISTENER);
                Shizuku.addRequestPermissionResultListener(PERMISSION_LISTENER);
            } catch (Throwable t) {
                listenersRegistered = false;
                Log.w(TAG, "Shizuku listener init failed: " + t.getMessage());
            }
        }
    }

    public static void addStatusListener(StatusListener listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    public static void removeStatusListener(StatusListener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        MAIN_HANDLER.post(() -> {
            for (StatusListener l : LISTENERS) {
                try { l.onShizukuStatusChanged(); } catch (Exception ignored) {}
            }
        });
    }

    public static boolean isAvailable() {
        try {
            return Shizuku.pingBinder() && !Shizuku.isPreV11();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasPermission() {
        if (!isAvailable()) return false;
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isActive(Context context) {
        if (context == null) return false;
        return new SettingsManager(context).isShizukuEnabled() && hasPermission();
    }

    public static void disconnect(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        SettingsManager sm = new SettingsManager(app);
        sm.setShizukuDisconnectedByUser(true);
        sm.setShizukuEnabled(false);
        unbind(app);
    }

    public static void autoEnableIfPermitted(Context context) {
        if (context == null || !hasPermission()) return;
        Context app = context.getApplicationContext();
        SettingsManager sm = new SettingsManager(app);
        if (sm.isShizukuDisconnectedByUser()) return;
        if (!sm.isShizukuEnabled()) {
            sm.setShizukuEnabled(true);
        }
        ensureBound(app);
        grantElevatedPermissionsAsync(app);
    }

    public static boolean isServiceConnected() {
        IShizukuShellService svc = shellService;
        if (svc == null) return false;
        try {
            return svc.asBinder().pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean requestPermission(Context context) {
        init(context);
        if (!isAvailable()) return false;
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                SettingsManager sm = new SettingsManager(context);
                sm.setShizukuDisconnectedByUser(false);
                sm.setShizukuEnabled(true);
                ensureBound(context);
                grantElevatedPermissionsAsync(context);
                notifyListeners();
                return true;
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                return false;
            }
            Shizuku.requestPermission(REQUEST_CODE);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "Failed requesting Shizuku permission", t);
            return false;
        }
    }

    public static void ensureBound(Context context) {
        init(context);
        if (!hasPermission()) return;
        synchronized (LOCK) {
            if (isServiceConnected() || isBinding) return;
            isBinding = true;
            bindLatch = new CountDownLatch(1);
        }
        try {
            Shizuku.bindUserService(buildServiceArgs(context), SERVICE_CONNECTION);
        } catch (Throwable t) {
            Log.w(TAG, "Failed binding Shizuku user service", t);
            synchronized (LOCK) {
                isBinding = false;
                releaseLatchLocked();
            }
        }
    }

    public static void unbind(Context context) {
        if (context == null) return;
        synchronized (LOCK) {
            shellService = null;
            isBinding = false;
            releaseLatchLocked();
        }
        if (!isAvailable()) return;
        try {
            Shizuku.unbindUserService(buildServiceArgs(context), SERVICE_CONNECTION, true);
        } catch (Throwable ignored) {}
        notifyListeners();
    }

    private static IShizukuShellService awaitService(Context context) {
        if (context == null || !new SettingsManager(context).isShizukuEnabled()) return null;
        if (isServiceConnected()) return shellService;
        if (!hasPermission()) return null;
        ensureBound(context);
        CountDownLatch latch = bindLatch;
        if (latch != null && Looper.myLooper() != Looper.getMainLooper()) {
            try {
                latch.await(2000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        return isServiceConnected() ? shellService : null;
    }

    public static String exec(Context context, String command) {
        IShizukuShellService svc = awaitService(context);
        if (svc == null) return null;
        try {
            return svc.exec(command);
        } catch (Throwable t) {
            Log.w(TAG, "Shizuku exec failed: " + t.getMessage());
            return null;
        }
    }

    public static void execAsync(Context context, String command) {
        Context ctx = context.getApplicationContext();
        IO_EXECUTOR.execute(() -> exec(ctx, command));
    }

    public static String readFile(Context context, String path) {
        IShizukuShellService svc = awaitService(context);
        if (svc == null) return null;
        try {
            return svc.readFile(path);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void grantElevatedPermissionsAsync(Context context) {
        if (context == null || !hasPermission()) return;
        final Context ctx = context.getApplicationContext();
        final String pkg = ctx.getPackageName();
        IO_EXECUTOR.execute(() ->
                exec(ctx, "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS"));
        if (!isProjectMediaSettled(ctx)) queueProjectMediaSync(ctx);
    }

    public static void syncProjectMediaAsync(Context context) {
        if (context == null || !isActive(context)) return;
        queueProjectMediaSync(context.getApplicationContext());
    }

    // Ensures PROJECT_MEDIA matches capture mode right before launching capture intent
    public static void syncProjectMediaNow(Context context) {
        if (context == null) return;
        Context ctx = context.getApplicationContext();
        autoEnableIfPermitted(ctx);
        if (!isActive(ctx) || isProjectMediaSettled(ctx)) return;
        try {
            queueProjectMediaSync(ctx).get(450L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {}
    }

    private static Future<?> queueProjectMediaSync(Context ctx) {
        PENDING_PROJECT_MEDIA_SYNCS.incrementAndGet();
        return IO_EXECUTOR.submit(() -> {
            try {
                applyProjectMediaMode(ctx);
            } finally {
                PENDING_PROJECT_MEDIA_SYNCS.decrementAndGet();
            }
        });
    }

    // Reads the mode when it runs, so an older queued sync never restores an old mode
    private static void applyProjectMediaMode(Context ctx) {
        int captureMode = new SettingsManager(ctx).getCaptureMode();
        if (isProjectMediaSynced(ctx, captureMode)) return;
        String mode = captureMode == SettingsManager.CAPTURE_MODE_SINGLE_APP ? "default" : "allow";
        exec(ctx, "appops set " + ctx.getPackageName() + " PROJECT_MEDIA " + mode);
    }

    private static boolean isProjectMediaSettled(Context ctx) {
        return PENDING_PROJECT_MEDIA_SYNCS.get() == 0
                && isProjectMediaSynced(ctx, new SettingsManager(ctx).getCaptureMode());
    }

    @VisibleForTesting
    static boolean isProjectMediaSynced(Context context, int captureMode) {
        AppOpsManager appOps = context.getSystemService(AppOpsManager.class);
        if (appOps == null) return false;
        int mode = appOps.unsafeCheckOpRawNoThrow(
                OP_PROJECT_MEDIA, Process.myUid(), context.getPackageName());
        boolean needsPrompt = captureMode == SettingsManager.CAPTURE_MODE_SINGLE_APP;
        return (mode == AppOpsManager.MODE_ALLOWED) != needsPrompt;
    }

    public static String getStatusText(Context context) {
        if (!isAvailable()) {
            return context.getString(R.string.shizuku_status_not_running);
        }
        if (!hasPermission()) {
            return context.getString(R.string.shizuku_status_permission_needed);
        }
        if (!new SettingsManager(context).isShizukuEnabled()) {
            return context.getString(R.string.shizuku_status_disconnected);
        }
        if (isServiceConnected()) {
            return context.getString(R.string.shizuku_status_connected);
        }
        return context.getString(R.string.shizuku_status_ready);
    }

    private static Shizuku.UserServiceArgs buildServiceArgs(Context context) {
        Context app = context.getApplicationContext();
        return new Shizuku.UserServiceArgs(
                new ComponentName(app.getPackageName(), ShizukuShellService.class.getName()))
                .daemon(false)
                .processNameSuffix("shizuku")
                .tag(SERVICE_TAG)
                .version(getVersionCode(app));
    }

    @SuppressWarnings("deprecation")
    private static int getVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) info.getLongVersionCode();
            }
            return info.versionCode;
        } catch (Exception e) {
            return 1;
        }
    }

    private static void releaseLatchLocked() {
        if (bindLatch != null) {
            bindLatch.countDown();
            bindLatch = null;
        }
    }
}
