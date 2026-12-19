package com.zygisk_enc.RecorderX;

import android.annotation.SuppressLint;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Process;
import android.util.Log;
import android.view.Surface;
import androidx.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;

// Thin Java bridge to the native Rust NDK recording engine library
public final class NativeRecordingEngine {
    private static final String TAG = "RecorderX_Native";
    private static final boolean LIBRARY_LOADED;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("recorderx_engine");
            loaded = true;
            Log.i(TAG, "Loaded native Rust engine librecorderx_engine.so");
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "Native Rust engine unavailable: " + e.getMessage());
        }
        LIBRARY_LOADED = loaded;
    }

    public static boolean isAvailable() {
        return LIBRARY_LOADED;
    }

    private final Object stateLock = new Object();
    private long nativeHandle = 0L;
    private final AtomicBoolean systemAudioRunning = new AtomicBoolean(false);
    private Thread systemAudioThread;
    private AudioRecord systemAudioRecord;

    public boolean startSession(
            int outputFd,
            int width,
            int height,
            int fps,
            int bitrateBps,
            int bitrateModeIndex,
            int codecIndex,
            int audioSourceIndex,
            int audioQualityIndex,
            int captureModeIndex,
            int sourceWidth,
            int sourceHeight,
            @Nullable Rect initialCrop,
            int audioMixBalance,
            boolean hdrEnabled,
            @Nullable MediaProjection projection) {
        if (!LIBRARY_LOADED) {
            return false;
        }
        int left = initialCrop != null ? initialCrop.left : 0;
        int top = initialCrop != null ? initialCrop.top : 0;
        int right = initialCrop != null ? initialCrop.right : 0;
        int bottom = initialCrop != null ? initialCrop.bottom : 0;

        long handle = nativeStartSession(
                outputFd,
                width,
                height,
                fps,
                bitrateBps,
                bitrateModeIndex,
                codecIndex,
                audioSourceIndex,
                audioQualityIndex,
                captureModeIndex,
                sourceWidth,
                sourceHeight,
                left,
                top,
                right,
                bottom,
                audioMixBalance,
                hdrEnabled);
        if (handle == 0L) {
            return false;
        }
        synchronized (stateLock) {
            nativeHandle = handle;
        }
        if ((audioSourceIndex == 2 || audioSourceIndex == 3) && projection != null) {
            int[] params = nativeGetActiveParams(handle);
            int sampleRate = (params != null && params.length >= 8 && params[7] > 0)
                    ? params[7]
                    : resolveAudioSampleRate(audioQualityIndex);
            if (params == null || params.length < 8 || params[7] > 0) {
                startSystemAudioFeeder(projection, sampleRate);
            }
        }
        return true;
    }

    public long getNativeHandle() {
        return getHandle();
    }

    @Nullable
    public Surface getCaptureSurface() {
        long handle = getHandle();
        return handle != 0L ? nativeGetCaptureSurface(handle) : null;
    }

    @Nullable
    public String getActiveCodecName() {
        long handle = getHandle();
        return handle != 0L ? nativeGetActiveCodecName(handle) : null;
    }

    // Returns [width, height, fps, bitrateBps, isSw, codecIdx, bitrateModeIdx, audioHz]
    @Nullable
    public int[] getActiveParams() {
        long handle = getHandle();
        return handle != 0L ? nativeGetActiveParams(handle) : null;
    }

    public long getActiveDurationMs() {
        long handle = getHandle();
        return handle != 0L ? nativeGetActiveDurationMs(handle) : 0L;
    }

    public void requestSyncFrame() {
        long handle = getHandle();
        if (handle != 0L) {
            nativeRequestSyncFrame(handle);
        }
    }

    public boolean isPaused() {
        long handle = getHandle();
        return handle != 0L && nativeIsPaused(handle);
    }

    public boolean isMicMuted() {
        long handle = getHandle();
        return handle == 0L || nativeIsMicMuted(handle);
    }

    public void updateCropRect(@Nullable Rect rect) {
        if (rect == null) return;
        long handle = getHandle();
        if (handle != 0L) {
            nativeUpdateCropRect(handle, rect.left, rect.top, rect.right, rect.bottom);
        }
    }

    public void setMicMuted(boolean muted) {
        long handle = getHandle();
        if (handle != 0L) {
            nativeSetMicMuted(handle, muted);
        }
    }

    public void setAudioMixBalance(int balanceIdx) {
        long handle = getHandle();
        if (handle != 0L) {
            nativeSetAudioMixBalance(handle, balanceIdx);
        }
    }

    public boolean setVideoBitrate(int bitrateBps) {
        long handle = getHandle();
        return handle != 0L && bitrateBps > 0 && nativeSetVideoBitrate(handle, bitrateBps);
    }

    public void pause() {
        long handle = getHandle();
        if (handle != 0L) {
            nativePause(handle);
        }
    }

    public void resume() {
        long handle = getHandle();
        if (handle != 0L) {
            nativeResume(handle);
        }
    }

    public long getWrittenVideoFrames() {
        long handle = getHandle();
        return handle != 0L ? nativeGetWrittenVideoFrames(handle) : 0L;
    }

    // Stops session, finalizes MP4 output, and frees all native Rust resources
    public long stopAndDestroy() {
        stopSystemAudioFeeder();
        long handle;
        synchronized (stateLock) {
            handle = nativeHandle;
            nativeHandle = 0L;
        }
        if (handle == 0L) {
            return 0L;
        }
        return nativeStopAndDestroy(handle);
    }

    public static int sampleGpuPercent() {
        return LIBRARY_LOADED ? nativeSampleGpuPercent() : -1;
    }

    @Nullable
    public static int[] sampleStats(long sessionHandle) {
        return LIBRARY_LOADED ? nativeSampleStats(sessionHandle) : null;
    }

    public static void resetStatsTracker() {
        if (LIBRARY_LOADED) {
            nativeResetStatsTracker();
        }
    }

    @Nullable
    public static String formatRecordingFilename(String rawTemplate, String timestamp) {
        if (!LIBRARY_LOADED) {
            return null;
        }
        return nativeFormatRecordingFilename(rawTemplate != null ? rawTemplate : "", timestamp != null ? timestamp : "");
    }

    @Nullable
    public static int[] resolveResolution(
            int screenW,
            int screenH,
            int resolutionIdx,
            boolean isLandscape,
            int widthAlignment,
            int heightAlignment) {
        if (!LIBRARY_LOADED) {
            return null;
        }
        return nativeResolveResolution(screenW, screenH, resolutionIdx, isLandscape, widthAlignment, heightAlignment);
    }

    @Nullable
    public static int[] resolveCropDimensions(
            int screenW,
            int screenH,
            float left,
            float top,
            float right,
            float bottom,
            int widthAlignment,
            int heightAlignment) {
        if (!LIBRARY_LOADED) {
            return null;
        }
        return nativeResolveCropDimensions(screenW, screenH, left, top, right, bottom, widthAlignment, heightAlignment);
    }

    public static int computeDynamicBitrate(int width, int height, int fps, int codecIndex) {
        if (!LIBRARY_LOADED) {
            return -1;
        }
        return nativeComputeDynamicBitrate(width, height, fps, codecIndex);
    }

    private long getHandle() {
        synchronized (stateLock) {
            return nativeHandle;
        }
    }

    private static int resolveAudioSampleRate(int audioQualityIndex) {
        if (audioQualityIndex == 0) return 32_000;
        if (audioQualityIndex == 2) return 48_000;
        return 44_100;
    }

    @SuppressLint("MissingPermission")
    private void startSystemAudioFeeder(MediaProjection projection, int sampleRate) {
        int channelMask = AudioFormat.CHANNEL_IN_STEREO;
        int encoding = AudioFormat.ENCODING_PCM_16BIT;
        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, encoding);
        if (minBuf <= 0) {
            Log.w(TAG, "System AudioRecord minBufferSize invalid for " + sampleRate + "Hz");
            return;
        }
        int bufSize = Math.max(minBuf * 4, 8192);
        try {
            AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build();
            AudioRecord record = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(encoding)
                            .setSampleRate(sampleRate)
                            .setChannelMask(channelMask)
                            .build())
                    .setBufferSizeInBytes(bufSize)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                Log.w(TAG, "System AudioRecord failed to initialize");
                return;
            }
            systemAudioRecord = record;
            systemAudioRunning.set(true);
            record.startRecording();

            systemAudioThread = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) {}
                ByteBuffer direct = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder());
                while (systemAudioRunning.get()) {
                    direct.clear();
                    int read = record.read(direct, direct.capacity());
                    if (read > 0) {
                        long handle = getHandle();
                        if (handle != 0L) {
                            nativePushSystemAudioPcm(handle, direct, read);
                        }
                    } else if (read < 0) {
                        break;
                    }
                }
            }, "RecorderX_SysAudioFeed");
            systemAudioThread.start();
        } catch (Throwable t) {
            Log.w(TAG, "System audio feeder failed to start: " + t.getMessage());
            stopSystemAudioFeeder();
        }
    }

    private void stopSystemAudioFeeder() {
        systemAudioRunning.set(false);
        AudioRecord rec = systemAudioRecord;
        systemAudioRecord = null;
        if (rec != null) {
            try { rec.stop(); } catch (Exception ignored) {}
        }
        Thread t = systemAudioThread;
        systemAudioThread = null;
        if (t != null) {
            try { t.join(300); } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (rec != null) {
            try { rec.release(); } catch (Exception ignored) {}
        }
    }

    // Native JNI entrypoints implemented in native/src/ndk/jni_bridge.rs
    private static native long nativeStartSession(
            int outputFd,
            int width,
            int height,
            int fps,
            int bitrateBps,
            int bitrateModeIdx,
            int codecIdx,
            int audioSourceIdx,
            int audioQualityIdx,
            int captureModeIdx,
            int sourceWidth,
            int sourceHeight,
            int cropLeft,
            int cropTop,
            int cropRight,
            int cropBottom,
            int audioMixBalanceIdx,
            boolean hdrEnabled);

    @Nullable
    private static native Surface nativeGetCaptureSurface(long handle);

    @Nullable
    private static native String nativeGetActiveCodecName(long handle);

    @Nullable
    private static native int[] nativeGetActiveParams(long handle);

    private static native long nativeGetActiveDurationMs(long handle);

    private static native void nativeRequestSyncFrame(long handle);

    private static native boolean nativeIsPaused(long handle);

    private static native boolean nativeIsMicMuted(long handle);

    private static native int nativePushSystemAudioPcm(long handle, ByteBuffer directBuffer, int lengthBytes);

    private static native void nativeUpdateCropRect(long handle, int left, int top, int right, int bottom);

    private static native void nativeSetMicMuted(long handle, boolean muted);

    private static native void nativeSetAudioMixBalance(long handle, int balanceIdx);

    private static native boolean nativeSetVideoBitrate(long handle, int bitrateBps);

    private static native void nativePause(long handle);

    private static native void nativeResume(long handle);

    private static native long nativeGetWrittenVideoFrames(long handle);

    private static native long nativeStopAndDestroy(long handle);

    private static native int nativeSampleGpuPercent();

    @Nullable
    private static native int[] nativeSampleStats(long sessionHandle);

    private static native void nativeResetStatsTracker();

    @Nullable
    private static native String nativeFormatRecordingFilename(String rawTemplate, String timestamp);

    @Nullable
    private static native int[] nativeResolveResolution(
            int screenW,
            int screenH,
            int resolutionIdx,
            boolean isLandscape,
            int widthAlignment,
            int heightAlignment);

    @Nullable
    private static native int[] nativeResolveCropDimensions(
            int screenW,
            int screenH,
            float left,
            float top,
            float right,
            float bottom,
            int widthAlignment,
            int heightAlignment);

    private static native int nativeComputeDynamicBitrate(int width, int height, int fps, int codecIdx);
}
