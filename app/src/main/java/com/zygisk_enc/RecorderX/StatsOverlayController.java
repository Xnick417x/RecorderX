package com.zygisk_enc.RecorderX;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class StatsOverlayController {
    private static final String TAG = "RecorderX_Stats";
    private static final String PREFS_NAME = "stats_overlay_prefs";

    private static final String[] GPU_PCT_PATHS = {
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/module/ged/parameters/gpu_loading",
        "/sys/class/misc/mali0/device/utilization",
        "/sys/kernel/gpu/gpu_busy",
        "/proc/mali/utilization"
    };
    private static final String GPU_PAIR_PATH = "/sys/class/kgsl/kgsl-3d0/gpubusy";

    private static StatsOverlayController sInstance;

    public static synchronized StatsOverlayController getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new StatsOverlayController(context.getApplicationContext());
        }
        return sInstance;
    }

    public static synchronized boolean isOverlayShowing() {
        return sInstance != null && sInstance.isShowing;
    }

    public static void refreshActiveTheme(Context context) {
        StatsOverlayController inst;
        synchronized (StatsOverlayController.class) {
            inst = sInstance;
        }
        if (inst != null && inst.isShowing) {
            inst.refreshTheme();
        }
    }

    private final Context context;
    private final WindowManager windowManager;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView hudView;
    private WindowManager.LayoutParams params;
    private volatile boolean isShowing = false;
    private ScheduledExecutorService scheduler;
    private String lastFpsStr = "--";
    private String lastCpuStr = "--";
    private String lastGpuStr = "--";
    private String lastRateStr = null;

    private long prevCpuTotal = -1L;
    private long prevCpuIdle = -1L;
    private long prevRecFrames = -1L;
    private long prevRecFramesMs = 0L;
    private int choreographerFrames = 0;
    private long choreographerWindowStartMs = 0L;
    private volatile int displayFps = 0;

    private int initialX, initialY;
    private float initialTouchX, initialTouchY;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isShowing) return;
            long nowMs = SystemClock.elapsedRealtime();
            if (choreographerWindowStartMs == 0L) {
                choreographerWindowStartMs = nowMs;
            }
            choreographerFrames++;
            long elapsed = nowMs - choreographerWindowStartMs;
            if (elapsed >= 1000L) {
                displayFps = Math.round((choreographerFrames * 1000f) / elapsed);
                choreographerFrames = 0;
                choreographerWindowStartMs = nowMs;
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private StatsOverlayController(Context context) {
        this.context = context;
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @SuppressLint("ClickableViewAccessibility")
    public void show() {
        mainHandler.post(() -> {
            if (isShowing) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    && !android.provider.Settings.canDrawOverlays(context)) {
                return;
            }

            int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
            );
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = prefs.getInt("hud_x", dpToPx(16));
            params.y = prefs.getInt("hud_y", dpToPx(64));

            hudView = new TextView(context);
            hudView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            hudView.setTextSize(11f);
            hudView.setTextColor(Color.WHITE);
            hudView.setPadding(dpToPx(10), dpToPx(5), dpToPx(10), dpToPx(5));
            lastFpsStr = "--";
            lastCpuStr = "--";
            lastGpuStr = "--";
            lastRateStr = null;
            applyHudThemeLocked();

            hudView.setOnTouchListener((v, event) -> {
                if (params == null || hudView == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = params.x;
                        initialY = params.y;
                        initialTouchX = event.getRawX();
                        initialTouchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int nx = initialX + (int) (event.getRawX() - initialTouchX);
                        int ny = initialY + (int) (event.getRawY() - initialTouchY);
                        Point screen = SettingsManager.getDisplaySize(context);
                        int w = Math.max(1, hudView.getWidth());
                        int h = Math.max(1, hudView.getHeight());
                        params.x = Math.max(0, Math.min(nx, Math.max(0, screen.x - w)));
                        params.y = Math.max(0, Math.min(ny, Math.max(0, screen.y - h)));
                        try { windowManager.updateViewLayout(hudView, params); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        prefs.edit().putInt("hud_x", params.x).putInt("hud_y", params.y).apply();
                        return true;
                }
                return false;
            });

            try {
                windowManager.addView(hudView, params);
                isShowing = true;
                prevCpuTotal = -1L;
                prevCpuIdle = -1L;
                prevRecFrames = -1L;
                prevRecFramesMs = 0L;
                choreographerFrames = 0;
                choreographerWindowStartMs = 0L;
                displayFps = 0;
                NativeRecordingEngine.resetStatsTracker();
                Choreographer.getInstance().postFrameCallback(frameCallback);
                startPolling();
            } catch (Exception e) {
                Log.e(TAG, "Failed adding stats HUD overlay", e);
                hudView = null;
                isShowing = false;
            }
        });
    }

    public void dismiss() {
        mainHandler.post(() -> {
            isShowing = false;
            stopPolling();
            try { Choreographer.getInstance().removeFrameCallback(frameCallback); } catch (Exception ignored) {}
            if (hudView != null) {
                try {
                    if (hudView.isAttachedToWindow()) {
                        windowManager.removeViewImmediate(hudView);
                    }
                } catch (Exception ignored) {}
                hudView = null;
            }
        });
    }

    public void refreshTheme() {
        mainHandler.post(() -> {
            if (isShowing && hudView != null) {
                applyHudThemeLocked();
            }
        });
    }

    private void applyHudThemeLocked() {
        if (hudView == null) return;
        int accent = GlassStyleHelper.getActiveAccentColor(context);
        int uiTheme = GlassStyleHelper.getUiTheme(context);
        float radiusDp = uiTheme == GlassStyleHelper.UI_THEME_FROST ? 14f
                : (uiTheme == GlassStyleHelper.UI_THEME_SLATE ? 10f : 8f);
        hudView.setBackground(GlassStyleHelper.createThemedOverlayDrawable(context, radiusDp, accent));
        hudView.setText(formatThemedHudText(lastFpsStr, lastCpuStr, lastGpuStr, lastRateStr, accent));
    }

    private CharSequence formatThemedHudText(
            String fpsStr,
            String cpuStr,
            String gpuStr,
            String rateStr,
            int accent) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        appendStatSegment(sb, "FPS ", fpsStr, accent);
        sb.append("  ");
        appendStatSegment(sb, "CPU ", cpuStr, accent);
        sb.append("  ");
        appendStatSegment(sb, "GPU ", gpuStr, accent);
        if (rateStr != null && !rateStr.isEmpty()) {
            sb.append("  ");
            appendStatSegment(sb, "BR ", rateStr, accent);
        }
        return sb;
    }

    private void appendStatSegment(SpannableStringBuilder sb, String label, String value, int accent) {
        int start = sb.length();
        sb.append(label);
        sb.setSpan(new ForegroundColorSpan(accent), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int valStart = sb.length();
        sb.append(value);
        sb.setSpan(new ForegroundColorSpan(Color.WHITE), valStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    public void onConfigurationChanged() {
        mainHandler.post(() -> {
            if (!isShowing || hudView == null || params == null) return;
            Point screen = SettingsManager.getDisplaySize(context);
            int w = Math.max(1, hudView.getWidth());
            int h = Math.max(1, hudView.getHeight());
            params.x = Math.max(0, Math.min(params.x, Math.max(0, screen.x - w)));
            params.y = Math.max(0, Math.min(params.y, Math.max(0, screen.y - h)));
            try { windowManager.updateViewLayout(hudView, params); } catch (Exception ignored) {}
        });
    }

    private void startPolling() {
        stopPolling();
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(this::sampleAndUpdate, 200L, 1000L, TimeUnit.MILLISECONDS);
    }

    private void stopPolling() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    private void sampleAndUpdate() {
        if (!isShowing) return;
        int fps = -1;
        int cpu = -1;
        int gpu = -1;
        int kbps = -1;

        boolean activeRecording = false;
        if (NativeRecordingEngine.isAvailable()) {
            RecorderService svc = RecorderService.getInstance();
            activeRecording = (svc != null && RecorderService.isRecording());
            long handle = activeRecording ? svc.getNativeSessionHandle() : 0L;
            int[] sample = NativeRecordingEngine.sampleStats(handle);
            if (sample != null && sample.length >= 3) {
                fps = sample[0] > 0 ? sample[0] : displayFps;
                cpu = sample[1];
                gpu = sample[2];
                if (activeRecording && sample.length >= 4 && sample[3] >= 0) {
                    kbps = sample[3];
                }
            }
            if (cpu < 0 && ShizukuHelper.isServiceConnected()) {
                cpu = readCpuPercent();
            }
            if (gpu < 0 && ShizukuHelper.isServiceConnected()) {
                gpu = readGpuPercent();
            }
        } else {
            fps = readCurrentFps();
            cpu = readCpuPercent();
            gpu = readGpuPercent();
        }

        final String fpsStr = fps > 0 ? String.valueOf(fps) : "--";
        final String cpuStr = cpu >= 0 ? (cpu + "%") : "--";
        final String gpuStr = gpu >= 0 ? (gpu + "%") : "--";
        final String rateStr;
        if (!activeRecording) {
            rateStr = null;
        } else if (kbps >= 1000) {
            rateStr = String.format(Locale.US, "%.1fM", kbps / 1000f);
        } else if (kbps > 0) {
            rateStr = kbps + "K";
        } else {
            rateStr = "0.0M";
        }

        mainHandler.post(() -> {
            if (isShowing && hudView != null) {
                lastFpsStr = fpsStr;
                lastCpuStr = cpuStr;
                lastGpuStr = gpuStr;
                lastRateStr = rateStr;
                int accent = GlassStyleHelper.getActiveAccentColor(context);
                hudView.setText(formatThemedHudText(fpsStr, cpuStr, gpuStr, rateStr, accent));
            }
        });
    }

    private int readCurrentFps() {
        RecorderService svc = RecorderService.getInstance();
        if (svc != null && RecorderService.isRecording()) {
            long frames = svc.getWrittenVideoFrames();
            long nowMs = SystemClock.elapsedRealtime();
            if (frames >= 0L) {
                if (prevRecFrames >= 0L && frames >= prevRecFrames && nowMs > prevRecFramesMs) {
                    long df = frames - prevRecFrames;
                    long dt = nowMs - prevRecFramesMs;
                    prevRecFrames = frames;
                    prevRecFramesMs = nowMs;
                    int recFps = Math.round((df * 1000f) / dt);
                    if (recFps > 0) return recFps;
                } else {
                    prevRecFrames = frames;
                    prevRecFramesMs = nowMs;
                }
            }
        } else {
            prevRecFrames = -1L;
            prevRecFramesMs = 0L;
        }
        return displayFps;
    }

    private int readCpuPercent() {
        String procStat = readTextFile("/proc/stat");
        if (procStat != null) {
            int pct = parseProcStatCpu(procStat);
            if (pct >= 0) return pct;
        }
        return readCpuFreqFallbackPercent();
    }

    private int parseProcStatCpu(String text) {
        String firstLine = text.contains("\n") ? text.substring(0, text.indexOf('\n')) : text;
        String[] parts = firstLine.trim().split("\\s+");
        if (parts.length < 5 || !"cpu".equals(parts[0])) return -1;
        try {
            long user = Long.parseLong(parts[1]);
            long nice = Long.parseLong(parts[2]);
            long sys = Long.parseLong(parts[3]);
            long idle = Long.parseLong(parts[4]);
            long iowait = parts.length > 5 ? Long.parseLong(parts[5]) : 0L;
            long irq = parts.length > 6 ? Long.parseLong(parts[6]) : 0L;
            long softirq = parts.length > 7 ? Long.parseLong(parts[7]) : 0L;
            long steal = parts.length > 8 ? Long.parseLong(parts[8]) : 0L;

            long idleAll = idle + iowait;
            long total = user + nice + sys + idleAll + irq + softirq + steal;
            if (prevCpuTotal >= 0L && total > prevCpuTotal) {
                long dTotal = total - prevCpuTotal;
                long dIdle = Math.max(0L, idleAll - prevCpuIdle);
                prevCpuTotal = total;
                prevCpuIdle = idleAll;
                return (int) Math.max(0L, Math.min(100L, Math.round(((dTotal - dIdle) * 100.0) / dTotal)));
            }
            prevCpuTotal = total;
            prevCpuIdle = idleAll;
            return -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private int readCpuFreqFallbackPercent() {
        int cores = Runtime.getRuntime().availableProcessors();
        long curSum = 0L;
        long maxSum = 0L;
        for (int i = 0; i < cores; i++) {
            long cur = parseLongOrNeg(readLocalFirstLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq"));
            long max = parseLongOrNeg(readLocalFirstLine("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq"));
            if (cur > 0L && max > 0L) {
                curSum += Math.min(cur, max);
                maxSum += max;
            }
        }
        if (maxSum <= 0L) return -1;
        return (int) Math.max(0L, Math.min(100L, Math.round((curSum * 100.0) / maxSum)));
    }

    private int readGpuPercent() {
        for (String path : GPU_PCT_PATHS) {
            String raw = readTextFile(path);
            if (raw != null && !raw.isEmpty()) {
                int parsed = parseFirstInt(raw);
                if (parsed >= 0 && parsed <= 100) {
                    return parsed;
                }
            }
        }
        String pair = readTextFile(GPU_PAIR_PATH);
        return pair != null ? parseGpuBusyPair(pair) : -1;
    }

    // An idle GPU reports "0 0"
    static int parseGpuBusyPair(String pair) {
        String[] parts = pair.trim().split("\\s+");
        if (parts.length < 2) return -1;
        long busy = parseLongOrNeg(parts[0]);
        long total = parseLongOrNeg(parts[1]);
        if (busy < 0L || total < 0L) return -1;
        if (total == 0L) return 0;
        return (int) Math.min(100L, Math.round((busy * 100.0) / total));
    }

    private String readTextFile(String path) {
        String local = readLocalFirstLine(path);
        if (local != null) return local;
        if (ShizukuHelper.isServiceConnected()) {
            return ShizukuHelper.readFile(context, path);
        }
        return null;
    }

    private String readLocalFirstLine(String path) {
        File file = new File(path);
        if (!file.exists() || !file.canRead()) return null;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            return br.readLine();
        } catch (Exception e) {
            return null;
        }
    }

    private int parseFirstInt(String raw) {
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            } else if (digits.length() > 0) {
                break;
            }
        }
        if (digits.length() == 0) return -1;
        try {
            return Integer.parseInt(digits.toString());
        } catch (Exception e) {
            return -1;
        }
    }

    private static long parseLongOrNeg(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1L;
        try {
            return Long.parseLong(raw.trim());
        } catch (Exception e) {
            return -1L;
        }
    }

    private int dpToPx(float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}
