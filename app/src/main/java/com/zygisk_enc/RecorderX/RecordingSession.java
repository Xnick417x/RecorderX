package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioRecord;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaScannerConnection;
import android.media.projection.MediaProjection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

// Thin Android OS glue driving the native Rust NDK recording engine
public class RecordingSession {
    private static final String TAG = "RecorderX_Session";
    private static final long SYNC_NUDGE_DELAY_MS = 2000L;
    private static final int MAX_CONSECUTIVE_AUDIO_READ_ERRORS = 10;

    private static final class PauseInterval {
        final long startUs;
        final long endUs;

        PauseInterval(long startUs, long endUs) {
            this.startUs = startUs;
            this.endUs = endUs;
        }

        long durationUs() {
            return Math.max(0L, endUs - startUs);
        }
    }

    public interface SessionListener {
        void onSystemStop();
    }

    private final Context context;
    private final MediaProjection mediaProjection;
    private final SettingsManager settings;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object sessionLifecycleLock = new Object();
    private final AtomicBoolean isRecording = new AtomicBoolean(false);
    private final AtomicBoolean released = new AtomicBoolean(false);

    private NativeRecordingEngine nativeEngine;
    private VirtualDisplay virtualDisplay;
    private Surface captureSurface;
    private ParcelFileDescriptor pfd;
    private MediaProjection.Callback projectionCallback;
    private SessionListener listener;
    private Runnable syncNudgeRunnable;

    private volatile int sessionResolutionOverride = -1;
    private volatile int activeWidth;
    private volatile int activeHeight;
    private volatile int activeFps;
    private volatile int activeBitrate;
    private volatile int activeBitrateMode;
    private volatile String activeMime;
    private volatile String activeCodecName;
    private volatile boolean activeIsSoftware;
    private volatile long lastWrittenVideoFrames = 0L;
    private volatile long lastActiveDurationMs = 0L;

    private int requestedWidth;
    private int requestedHeight;
    private int requestedFps;
    private int requestedBitrate;
    private int requestedBitrateMode;
    private int activeAudioSource = 0;

    private String outputFilePath;
    private Uri outputUri;
    private boolean usingSafOutput = false;
    private String effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;

    private final Object screenshotLock = new Object();
    private ImageReader activeScreenshotReader;
    private VirtualDisplay activeScreenshotDisplay;
    private Runnable activeScreenshotTimeoutRunnable;

    private final Object pauseLock = new Object();
    private final List<PauseInterval> pauseIntervals = new ArrayList<>();
    private long activePauseStartUs = -1L;

    public RecordingSession(Context context, MediaProjection mediaProjection, SettingsManager settings) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.mediaProjection = mediaProjection;
        this.settings = settings;
    }

    public void setResolutionOverride(int resolutionIndex) {
        this.sessionResolutionOverride = resolutionIndex;
    }

    public void setListener(SessionListener listener) {
        this.listener = listener;
    }

    public String getOutputFilePath() { return outputFilePath; }
    public Uri getOutputUri() { return outputUri; }
    public String getEffectiveSaveDisplayPath() { return effectiveSaveDisplayPath; }
    public int getActiveFps() { return activeFps; }
    public int getActiveBitrate() { return activeBitrate; }

    public long getNativeSessionHandle() {
        NativeRecordingEngine eng = nativeEngine;
        return eng != null ? eng.getNativeHandle() : 0L;
    }

    public long getWrittenVideoFrames() {
        NativeRecordingEngine eng = nativeEngine;
        if (eng != null && eng.getNativeHandle() != 0L) {
            return eng.getWrittenVideoFrames();
        }
        return lastWrittenVideoFrames;
    }

    public boolean isPaused() {
        NativeRecordingEngine eng = nativeEngine;
        return eng != null && eng.isPaused();
    }

    public void pause() {
        NativeRecordingEngine eng = nativeEngine;
        if (isRecording.get() && eng != null) {
            eng.pause();
            Log.i(TAG, "Session paused");
        }
    }

    public void resume() {
        NativeRecordingEngine eng = nativeEngine;
        if (isRecording.get() && eng != null) {
            eng.resume();
            Log.i(TAG, "Session resumed");
        }
    }

    public long getActiveDurationMs() {
        NativeRecordingEngine eng = nativeEngine;
        if (eng != null && eng.getNativeHandle() != 0L) {
            return eng.getActiveDurationMs();
        }
        return lastActiveDurationMs;
    }

    public boolean isMicMuted() {
        NativeRecordingEngine eng = nativeEngine;
        return eng == null || eng.isMicMuted();
    }

    public void setMicMuted(boolean muted) {
        NativeRecordingEngine eng = nativeEngine;
        if (eng == null || !isRecording.get()) {
            return;
        }
        if (!muted && !hasRecordAudioPermission()) {
            Log.w(TAG, "Unmuting mic aborted: RECORD_AUDIO permission not granted");
            return;
        }
        eng.setMicMuted(muted);
        Log.i(TAG, "Microphone mute state changed to: " + muted);
    }

    public void setAudioMixBalance(int balanceIdx) {
        NativeRecordingEngine eng = nativeEngine;
        if (eng != null && isRecording.get()) {
            eng.setAudioMixBalance(balanceIdx);
        }
    }

    public boolean setVideoBitrate(int bitrateBps) {
        NativeRecordingEngine eng = nativeEngine;
        return eng != null && isRecording.get() && eng.setVideoBitrate(bitrateBps);
    }

    public void start() throws IOException {
        synchronized (sessionLifecycleLock) {
            if (released.get()) {
                throw new IOException("Recording session already stopped");
            }
            if (!NativeRecordingEngine.isAvailable()) {
                throw new IOException("Native Rust recording engine unavailable");
            }
            Log.i(TAG, "start() called. Initializing native Rust engine...");

            String fileName = buildOutputFilename();
            try {
                openOutputFileDescriptor(fileName);
                RecordingRecoveryHelper.markRecordingActive(
                        context, outputUri, outputFilePath, effectiveSaveDisplayPath, usingSafOutput);

                int captureMode = settings.getCaptureMode();
                int resIdx = sessionResolutionOverride != -1 ? sessionResolutionOverride : settings.getResolution();
                Point screen = SettingsManager.getDisplaySize(context);
                int sourceW = Math.max(2, screen.x);
                int sourceH = Math.max(2, screen.y);
                Rect initialCrop = null;
                int[] dims;

                if (captureMode == SettingsManager.CAPTURE_MODE_CUSTOM_AREA) {
                    CropAreaOverlayController cropCtrl = CropAreaOverlayController.getInstance(context);
                    cropCtrl.reloadFromSettings();
                    dims = settings.getCropAreaDimensions(16, 16);
                    initialCrop = cropCtrl.getLiveCropRect(sourceW, sourceH);
                } else {
                    dims = settings.getResolutionDimensions(resIdx, 2, 2);
                }

                dims = settings.fitToSelectedCodec(dims);
                requestedWidth = dims[0];
                requestedHeight = dims[1];
                requestedFps = settings.getFpsValue();
                int codecIdx = settings.getCodec();
                String requestedMime = settings.getVideoMimeType();
                requestedBitrateMode = settings.getBitrateMode() == 1
                        ? MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                        : MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR;
                int configBitrate = settings.isDynamicBitrate() ? 0 : settings.getBitrateValue();
                requestedBitrate = configBitrate > 0
                        ? configBitrate
                        : computeDynamicBitrate(requestedWidth, requestedHeight, requestedFps, requestedMime);

                activeAudioSource = resolvePermittedAudioSource(settings.getAudioSource());
                int audioQuality = settings.getAudioQuality();

                NativeRecordingEngine engine = new NativeRecordingEngine();
                boolean started = engine.startSession(
                        pfd.getFd(),
                        requestedWidth,
                        requestedHeight,
                        requestedFps,
                        configBitrate,
                        settings.getBitrateMode(),
                        codecIdx,
                        activeAudioSource,
                        audioQuality,
                        captureMode,
                        sourceW,
                        sourceH,
                        initialCrop,
                        settings.getAudioMixBalance(),
                        settings.isHdrEnabled(),
                        mediaProjection);
                if (!started) {
                    throw new IOException("Native Rust engine failed to start session");
                }
                nativeEngine = engine;

                readActiveEngineParams(engine, requestedMime);
                reportNegotiatedVideoConfig(requestedMime);

                Surface surface = engine.getCaptureSurface();
                if (surface == null) {
                    throw new IOException("Native Rust engine returned null capture surface");
                }
                captureSurface = surface;

                DisplayMetrics metrics = new DisplayMetrics();
                WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    wm.getDefaultDisplay().getRealMetrics(metrics);
                }
                int density = metrics.densityDpi > 0 ? metrics.densityDpi : 300;

                registerProjectionCallback();

                int vdWidth = captureMode == SettingsManager.CAPTURE_MODE_CUSTOM_AREA ? sourceW : activeWidth;
                int vdHeight = captureMode == SettingsManager.CAPTURE_MODE_CUSTOM_AREA ? sourceH : activeHeight;
                Log.d(TAG, "Creating VirtualDisplay (" + vdWidth + "x" + vdHeight
                        + " -> " + activeWidth + "x" + activeHeight + "@" + activeFps + "fps)");
                virtualDisplay = mediaProjection.createVirtualDisplay(
                        "Screen RecorderX",
                        vdWidth,
                        vdHeight,
                        density,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        captureSurface,
                        null,
                        null);
                if (virtualDisplay == null) {
                    throw new IOException("Failed to create virtual display");
                }

                if (captureMode == SettingsManager.CAPTURE_MODE_CUSTOM_AREA) {
                    final int finalSrcW = sourceW;
                    final int finalSrcH = sourceH;
                    CropAreaOverlayController.getInstance(context).setLiveCropListener(norm -> {
                        NativeRecordingEngine eng = nativeEngine;
                        if (eng == null || norm == null) return;
                        Rect r = new Rect(
                                Math.round(norm.left * finalSrcW),
                                Math.round(norm.top * finalSrcH),
                                Math.round(norm.right * finalSrcW),
                                Math.round(norm.bottom * finalSrcH));
                        eng.updateCropRect(r);
                    });
                }

                isRecording.set(true);
                scheduleStaticScreenSyncNudge();
                Log.i(TAG, "Native Rust recording session started successfully");
            } catch (Exception e) {
                Log.e(TAG, "CRITICAL: Failed to start recording session", e);
                stop();
                throw e;
            }
        }
    }

    public void stop() {
        synchronized (sessionLifecycleLock) {
            if (!released.compareAndSet(false, true)) return;
            cancelSyncNudge();
            cancelActiveScreenshot();
            isRecording.set(false);

            CropAreaOverlayController.getInstance(context).setLiveCropListener(null);

            if (projectionCallback != null) {
                try { mediaProjection.unregisterCallback(projectionCallback); } catch (Exception ignored) {}
                projectionCallback = null;
            }

            // Release VirtualDisplay before stopping Rust so EOS drains cleanly
            if (virtualDisplay != null) {
                try { virtualDisplay.release(); } catch (Exception ignored) {}
                virtualDisplay = null;
            }

            long resultFrames = -1L;
            NativeRecordingEngine engine = nativeEngine;
            nativeEngine = null;
            if (engine != null) {
                lastActiveDurationMs = engine.getActiveDurationMs();
                resultFrames = engine.stopAndDestroy();
                lastWrittenVideoFrames = Math.max(0L, resultFrames);
            }

            if (captureSurface != null) {
                try { captureSurface.release(); } catch (Exception ignored) {}
                captureSurface = null;
            }

            try { if (pfd != null) { pfd.close(); pfd = null; } } catch (Exception ignored) {}
            try { if (mediaProjection != null) mediaProjection.stop(); } catch (Exception ignored) {}

            finalizeOutputStorage(resultFrames >= 0L);

            long activeMs = Math.max(0L, lastActiveDurationMs);
            double avgFps = activeMs > 0L ? (lastWrittenVideoFrames * 1000.0d) / activeMs : 0.0d;
            Log.i(TAG, String.format(Locale.US,
                    "Session summary: writtenVideoFrames=%d, activeDurationMs=%d, avgFps=%.2f, configuredFps=%d",
                    lastWrittenVideoFrames, activeMs, avgFps, activeFps));
        }
    }

    private String buildOutputFilename() {
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String rawTemplate = settings.getNamingTemplate();
        String nativeName = NativeRecordingEngine.formatRecordingFilename(rawTemplate, timestamp);
        if (nativeName != null && !nativeName.isEmpty()) {
            return nativeName;
        }
        String sanitized = rawTemplate.replaceAll("[^a-zA-Z0-9_\\-{}, ]", "").trim();
        if (sanitized.isEmpty()) {
            sanitized = "RecorderX_{timestamp}";
        }
        return sanitized.replace("{timestamp}", timestamp) + ".mp4";
    }

    private int resolvePermittedAudioSource(int requestedSource) {
        if (requestedSource == 0) return 0;
        if (hasRecordAudioPermission()) return requestedSource;
        if (requestedSource == 1) {
            Log.w(TAG, "RECORD_AUDIO denied; falling back to video-only");
            notifyAudioFallbackToast();
            return 0;
        }
        if (requestedSource == 3) {
            Log.w(TAG, "RECORD_AUDIO denied; downgrading Sys+Mic to System-only");
            return 2;
        }
        return requestedSource;
    }

    private boolean hasRecordAudioPermission() {
        return context != null
                && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void readActiveEngineParams(NativeRecordingEngine engine, String requestedMime) {
        activeCodecName = engine.getActiveCodecName();
        int[] params = engine.getActiveParams();
        if (params != null && params.length >= 8) {
            activeWidth = params[0];
            activeHeight = params[1];
            activeFps = params[2];
            activeBitrate = params[3];
            activeIsSoftware = params[4] != 0;
            activeMime = mimeFromCodecIndex(params[5]);
            activeBitrateMode = params[6] == 1
                    ? MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                    : MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR;
            int audioSampleRate = params[7];
            if (activeAudioSource != 0 && audioSampleRate <= 0) {
                notifyAudioFallbackToast();
            }
        } else {
            activeWidth = requestedWidth;
            activeHeight = requestedHeight;
            activeFps = requestedFps;
            activeBitrate = requestedBitrate;
            activeBitrateMode = requestedBitrateMode;
            activeMime = requestedMime;
            activeIsSoftware = false;
        }
    }

    private void registerProjectionCallback() {
        if (projectionCallback != null) {
            try { mediaProjection.unregisterCallback(projectionCallback); } catch (Exception ignored) {}
        }
        projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (released.get()) {
                    return;
                }
                Log.i(TAG, "MediaProjection onStop() triggered by system");
                if (listener != null) {
                    listener.onSystemStop();
                } else {
                    stop();
                }
            }

            @Override
            public void onCapturedContentResize(int width, int height) {
                Log.d(TAG, "Captured content resized: " + width + "x" + height);
            }
        };
        mediaProjection.registerCallback(projectionCallback, mainHandler);
    }

    private void scheduleStaticScreenSyncNudge() {
        cancelSyncNudge();
        syncNudgeRunnable = () -> {
            NativeRecordingEngine eng = nativeEngine;
            if (!isRecording.get() || released.get() || eng == null) {
                return;
            }
            if (eng.getWrittenVideoFrames() == 0L) {
                Log.i(TAG, "Zero frames after 2s; nudging encoder sync frame");
                eng.requestSyncFrame();
            }
        };
        mainHandler.postDelayed(syncNudgeRunnable, SYNC_NUDGE_DELAY_MS);
    }

    private void cancelSyncNudge() {
        if (syncNudgeRunnable != null) {
            mainHandler.removeCallbacks(syncNudgeRunnable);
            syncNudgeRunnable = null;
        }
    }

    private void openOutputFileDescriptor(String fileName) throws IOException {
        usingSafOutput = false;
        outputUri = null;
        outputFilePath = null;
        effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;

        Uri customTree = settings.getCustomSaveTreeUri();
        if (customTree != null) {
            try {
                ContentResolver cr = context.getContentResolver();
                String treeDocId = DocumentsContract.getTreeDocumentId(customTree);
                Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(customTree, treeDocId);
                Uri docUri = DocumentsContract.createDocument(cr, parentDocUri, "video/mp4", fileName);
                if (docUri == null) {
                    throw new IOException("DocumentsContract.createDocument returned null");
                }
                ParcelFileDescriptor safPfd = cr.openFileDescriptor(docUri, "rw");
                if (safPfd == null) {
                    RecordingStorageHelper.deleteOutput(context, docUri, null);
                    throw new IOException("Failed to open SAF FileDescriptor");
                }
                pfd = safPfd;
                outputUri = docUri;
                usingSafOutput = true;
                effectiveSaveDisplayPath = settings.getSaveDirectoryDisplayPath();
                return;
            } catch (Exception e) {
                Log.w(TAG, "Custom SAF directory failed, falling back to /Movies/RecorderX", e);
                try { if (pfd != null) { pfd.close(); pfd = null; } } catch (Exception ignored) {}
                RecordingStorageHelper.deleteOutput(context, outputUri, null);
                outputUri = null;
                usingSafOutput = false;
                effectiveSaveDisplayPath = RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
                mainHandler.post(() -> android.widget.Toast.makeText(
                        context, R.string.toast_save_location_fallback, android.widget.Toast.LENGTH_LONG).show());
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RecorderX");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);

            outputUri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (outputUri == null) throw new IOException("Failed to create MediaStore entry");

            pfd = context.getContentResolver().openFileDescriptor(outputUri, "rw");
            if (pfd == null) throw new IOException("Failed to open FileDescriptor");
        } else {
            File storageDir = new File(Environment.getExternalStorageDirectory(), "RecorderX");
            if (!storageDir.exists() && !storageDir.mkdirs()) {
                storageDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "RecorderX");
                storageDir.mkdirs();
            }
            File file = new File(storageDir, fileName);
            outputFilePath = file.getAbsolutePath();
            pfd = ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE
                            | ParcelFileDescriptor.MODE_TRUNCATE
                            | ParcelFileDescriptor.MODE_READ_WRITE);
        }
    }

    private void finalizeOutputStorage(boolean muxerSucceeded) {
        RecordingRecoveryHelper.clearRecordingActive(context);
        if (!muxerSucceeded) {
            RecordingStorageHelper.deleteOutput(context, outputUri, outputFilePath);
            outputFilePath = null;
            outputUri = null;
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (outputUri != null && !usingSafOutput) {
                try {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Video.Media.IS_PENDING, 0);
                    context.getContentResolver().update(outputUri, values, null, null);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to clear IS_PENDING on MediaStore output", e);
                }
            }
        } else if (outputFilePath != null) {
            MediaScannerConnection.scanFile(context, new String[]{outputFilePath}, null, null);
        }
    }

    private void notifyAudioFallbackToast() {
        mainHandler.post(() -> android.widget.Toast.makeText(
                context, R.string.toast_audio_failed_video_only, android.widget.Toast.LENGTH_LONG).show());
    }

    private static String mimeFromCodecIndex(int idx) {
        if (idx == 1) return MediaFormat.MIMETYPE_VIDEO_HEVC;
        if (idx == 2 || idx == 3) return MediaFormat.MIMETYPE_VIDEO_AV1;
        return MediaFormat.MIMETYPE_VIDEO_AVC;
    }

    private static int codecIndexFromMime(String mime) {
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) return 1;
        if (MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)) return 2;
        return 0;
    }

    private String codecLabel(String mime) {
        if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime)) return "H.265";
        if (MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)) return "AV1";
        return "H.264";
    }

    private String bitrateModeLabel(int mode) {
        return mode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR ? "CBR" : "VBR";
    }

    // Report negotiated encoder parameters so fallbacks are never silent
    private void reportNegotiatedVideoConfig(String requestedMime) {
        if (activeMime == null) return;
        Log.i(TAG, String.format(Locale.US,
                "Video config negotiated: codec=%s (%s, sw=%b) | actual=%dx%d@%dfps %.2fMbps %s",
                activeMime, activeCodecName, activeIsSoftware,
                activeWidth, activeHeight, activeFps,
                activeBitrate / 1_000_000.0, bitrateModeLabel(activeBitrateMode)));

        if (activeIsSoftware && MediaFormat.MIMETYPE_VIDEO_AV1.equals(activeMime) && !settings.isSoftwareAv1Selected()) {
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, R.string.toast_hardware_av1_not_found, android.widget.Toast.LENGTH_LONG).show());
        }

        if (!activeMime.equals(requestedMime)) {
            final String codecMsg = context.getString(
                    R.string.toast_codec_fallback, codecLabel(requestedMime), codecLabel(activeMime));
            Log.w(TAG, codecMsg);
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, codecMsg, android.widget.Toast.LENGTH_LONG).show());
        }

        boolean adjusted = activeWidth != requestedWidth
                || activeHeight != requestedHeight
                || activeFps != requestedFps
                || activeBitrateMode != requestedBitrateMode;
        if (adjusted) {
            final String configMsg = context.getString(
                    R.string.toast_video_config_adjusted,
                    activeWidth, activeHeight, activeFps,
                    activeBitrate / 1_000_000.0, bitrateModeLabel(activeBitrateMode));
            Log.w(TAG, configMsg);
            mainHandler.post(() -> android.widget.Toast.makeText(
                    context, configMsg, android.widget.Toast.LENGTH_LONG).show());
        }
    }

    private void cleanupScreenshotResources(
            VirtualDisplay display,
            ImageReader reader,
            Runnable timeoutRunnable,
            Runnable onCompleted) {
        if (timeoutRunnable != null) {
            mainHandler.removeCallbacks(timeoutRunnable);
        }
        synchronized (screenshotLock) {
            if (activeScreenshotDisplay == display) activeScreenshotDisplay = null;
            if (activeScreenshotReader == reader) activeScreenshotReader = null;
            if (activeScreenshotTimeoutRunnable == timeoutRunnable) activeScreenshotTimeoutRunnable = null;
        }
        if (display != null) {
            try { display.release(); } catch (Exception ignored) {}
        }
        if (reader != null) {
            try { reader.close(); } catch (Exception ignored) {}
        }
        if (onCompleted != null) {
            mainHandler.post(onCompleted);
        }
    }

    private void cancelActiveScreenshot() {
        VirtualDisplay display;
        ImageReader reader;
        Runnable timeout;
        synchronized (screenshotLock) {
            display = activeScreenshotDisplay;
            reader = activeScreenshotReader;
            timeout = activeScreenshotTimeoutRunnable;
            activeScreenshotDisplay = null;
            activeScreenshotReader = null;
            activeScreenshotTimeoutRunnable = null;
        }
        cleanupScreenshotResources(display, reader, timeout, null);
    }

    private void finishScreenshotAttempt(
            AtomicBoolean finished,
            VirtualDisplay display,
            ImageReader reader,
            Runnable timeoutRunnable,
            Runnable onCompleted) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        cleanupScreenshotResources(display, reader, timeoutRunnable, onCompleted);
    }

    public void takeScreenshot(final Runnable onCompleted) {
        cancelActiveScreenshot();
        if (released.get() || activeWidth <= 0 || activeHeight <= 0) {
            if (onCompleted != null) mainHandler.post(onCompleted);
            return;
        }

        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) wm.getDefaultDisplay().getRealMetrics(metrics);
        int density = metrics.densityDpi > 0 ? metrics.densityDpi : 300;

        final AtomicBoolean finished = new AtomicBoolean(false);
        ImageReader imageReader = null;
        VirtualDisplay screenDisplay = null;
        Runnable timeoutRunnable = null;

        try {
            @SuppressLint("WrongConstant")
            ImageReader createdReader = ImageReader.newInstance(
                    activeWidth, activeHeight, PixelFormat.RGBA_8888, 2);
            imageReader = createdReader;

            VirtualDisplay createdDisplay = mediaProjection.createVirtualDisplay(
                    "Screenshot",
                    activeWidth, activeHeight, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    createdReader.getSurface(), null, null);
            screenDisplay = createdDisplay;

            if (createdDisplay == null) {
                finishScreenshotAttempt(finished, null, createdReader, null, onCompleted);
                return;
            }

            final VirtualDisplay finalDisplay = createdDisplay;
            final ImageReader finalReader = createdReader;
            final Runnable finalTimeout = () -> {
                Log.w(TAG, "Screenshot timed out waiting for frame");
                finishScreenshotAttempt(finished, finalDisplay, finalReader, null, onCompleted);
            };
            timeoutRunnable = finalTimeout;

            synchronized (screenshotLock) {
                activeScreenshotDisplay = finalDisplay;
                activeScreenshotReader = finalReader;
                activeScreenshotTimeoutRunnable = finalTimeout;
            }
            mainHandler.postDelayed(finalTimeout, 3000L);

            createdReader.setOnImageAvailableListener(reader -> {
                if (finished.get()) return;
                Image image;
                try {
                    image = reader.acquireLatestImage();
                } catch (Exception ignored) {
                    return;
                }
                if (image == null) {
                    return;
                }
                if (!finished.compareAndSet(false, true)) {
                    try { image.close(); } catch (Exception ignored) {}
                    return;
                }

                Bitmap rawBitmap = null;
                Bitmap outputBitmap = null;
                try {
                    Image.Plane[] planes = image.getPlanes();
                    ByteBuffer buffer = planes[0].getBuffer();
                    int pixelStride = planes[0].getPixelStride();
                    int rowStride = planes[0].getRowStride();
                    int rowPadding = rowStride - pixelStride * activeWidth;

                    rawBitmap = Bitmap.createBitmap(
                            activeWidth + (rowPadding / pixelStride),
                            activeHeight,
                            Bitmap.Config.ARGB_8888);
                    rawBitmap.copyPixelsFromBuffer(buffer);

                    if (rowPadding == 0) {
                        outputBitmap = rawBitmap;
                    } else {
                        outputBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, activeWidth, activeHeight);
                        if (outputBitmap != rawBitmap) {
                            rawBitmap.recycle();
                            rawBitmap = null;
                        }
                    }

                    // Close Image before closing ImageReader inside finally cleanup
                    image.close();
                    image = null;

                    saveScreenshotToDisk(outputBitmap);
                } catch (Throwable t) {
                    Log.e(TAG, "Failed to capture screenshot", t);
                } finally {
                    if (image != null) {
                        try { image.close(); } catch (Exception ignored) {}
                    }
                    if (outputBitmap != null && !outputBitmap.isRecycled()) {
                        outputBitmap.recycle();
                    }
                    if (rawBitmap != null && rawBitmap != outputBitmap && !rawBitmap.isRecycled()) {
                        rawBitmap.recycle();
                    }
                    cleanupScreenshotResources(finalDisplay, finalReader, finalTimeout, onCompleted);
                }
            }, mainHandler);
        } catch (Throwable t) {
            Log.e(TAG, "Failed to initialize screenshot capture", t);
            finishScreenshotAttempt(finished, screenDisplay, imageReader, timeoutRunnable, onCompleted);
        }
    }

    private void saveScreenshotToDisk(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) return;
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String fileName = "Screenshot_" + timestamp + ".png";

        Uri insertedUri = null;
        File legacyFile = null;
        OutputStream fos = null;
        boolean saved = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RecorderX");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);

                insertedUri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (insertedUri == null) throw new IOException("Failed to create MediaStore entry");
                fos = context.getContentResolver().openOutputStream(insertedUri);
            } else {
                File storageDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "RecorderX");
                storageDir.mkdirs();
                legacyFile = new File(storageDir, fileName);
                fos = new FileOutputStream(legacyFile);
            }

            if (fos == null) {
                throw new IOException("Failed to open screenshot OutputStream");
            }
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                throw new IOException("Bitmap.compress returned false");
            }
            fos.flush();
            fos.close();
            fos = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && insertedUri != null) {
                ContentValues doneValues = new ContentValues();
                doneValues.put(MediaStore.Images.Media.IS_PENDING, 0);
                context.getContentResolver().update(insertedUri, doneValues, null, null);
            }
            saved = true;

            mainHandler.post(() ->
                    android.widget.Toast.makeText(context, R.string.toast_screenshot_saved, android.widget.Toast.LENGTH_SHORT).show());
        } catch (Exception e) {
            Log.e(TAG, "Error saving screenshot", e);
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Exception ignored) {}
            }
            if (!saved) {
                String deletePath = legacyFile != null ? legacyFile.getAbsolutePath() : null;
                if (insertedUri != null || deletePath != null) {
                    RecordingStorageHelper.deleteOutput(context, insertedUri, deletePath);
                }
            }
        }
    }

    // Pure-Java fallbacks kept as seams for host JVM Robolectric tests
    @VisibleForTesting
    static int alignDimensionDown(int value, int alignment) {
        if (alignment <= 1) return value;
        int aligned = (value / alignment) * alignment;
        return aligned > 0 ? aligned : value;
    }

    @VisibleForTesting
    static int computeDynamicBitrate(int width, int height, int fps, String mime) {
        int nativeVal = NativeRecordingEngine.computeDynamicBitrate(width, height, fps, codecIndexFromMime(mime));
        if (nativeVal > 0) {
            return nativeVal;
        }
        double pixels = Math.max(1.0d, (double) width * (double) height);
        double resScale = Math.pow(pixels / 2_073_600.0d, 0.85d);
        double fpsScale = Math.pow(Math.max(1.0d, fps) / 30.0d, 0.65d);
        double codecFactor = MediaFormat.MIMETYPE_VIDEO_AV1.equals(mime)
                ? 0.70d
                : (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime) ? 0.78d : 1.00d);
        long rawBps = Math.round(9_000_000.0d * resScale * fpsScale * codecFactor);
        long roundedBps = ((rawBps + 500_000L) / 1_000_000L) * 1_000_000L;
        return (int) Math.max(4_000_000L, Math.min(48_000_000L, roundedBps));
    }

    @VisibleForTesting
    void addPauseIntervalForTesting(long startUs, long endUs) {
        synchronized (pauseLock) {
            pauseIntervals.add(new PauseInterval(startUs, endUs));
        }
    }

    @VisibleForTesting
    void setActivePauseStartUsForTesting(long startUs) {
        synchronized (pauseLock) {
            activePauseStartUs = startUs;
        }
    }

    @VisibleForTesting
    long adjustForPausesUs(long sampleMonoUs) {
        long pauseOffsetUs = 0L;
        synchronized (pauseLock) {
            for (int i = 0; i < pauseIntervals.size(); i++) {
                PauseInterval interval = pauseIntervals.get(i);
                if (sampleMonoUs >= interval.endUs) {
                    pauseOffsetUs += interval.durationUs();
                } else if (sampleMonoUs > interval.startUs) {
                    pauseOffsetUs += (sampleMonoUs - interval.startUs);
                }
            }
            if (activePauseStartUs != -1L && sampleMonoUs > activePauseStartUs) {
                pauseOffsetUs += (sampleMonoUs - activePauseStartUs);
            }
        }
        return sampleMonoUs - pauseOffsetUs;
    }

    @VisibleForTesting
    static int mixPcmBuffers(
            ByteBuffer primary,
            byte[] primaryBytes,
            int primaryLen,
            ByteBuffer secondary,
            byte[] secondaryBytes,
            int secondaryLen) {
        int len = Math.min(primaryLen, secondaryLen);
        len = (len / 2) * 2;
        if (len <= 0) return primaryLen;

        primary.get(primaryBytes, 0, primaryLen);
        secondary.get(secondaryBytes, 0, secondaryLen);

        for (int i = 0; i < len; i += 2) {
            int s1 = (primaryBytes[i] & 0xFF) | (primaryBytes[i + 1] << 8);
            int s2 = (secondaryBytes[i] & 0xFF) | (secondaryBytes[i + 1] << 8);
            int sum = s1 + s2;
            int mixed;
            if (sum > 24576) {
                int excess = sum - 24576;
                mixed = 24576 + (int) ((excess * 8191L) / (excess + 8191L));
            } else if (sum < -24576) {
                int excess = -sum - 24576;
                mixed = -(24576 + (int) ((excess * 8191L) / (excess + 8191L)));
            } else {
                mixed = sum;
            }
            primaryBytes[i] = (byte) (mixed & 0xFF);
            primaryBytes[i + 1] = (byte) ((mixed >> 8) & 0xFF);
        }

        primary.clear();
        primary.put(primaryBytes, 0, primaryLen);
        primary.position(0);
        return primaryLen;
    }

    @VisibleForTesting
    static boolean isFatalAudioReadError(int readResult, int consecutiveErrors) {
        if (readResult == AudioRecord.ERROR_DEAD_OBJECT || readResult == AudioRecord.ERROR_INVALID_OPERATION) {
            return consecutiveErrors >= 3;
        }
        return consecutiveErrors >= MAX_CONSECUTIVE_AUDIO_READ_ERRORS;
    }
}
