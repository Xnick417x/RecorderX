package com.zygisk_enc.RecorderX;

import androidx.annotation.Nullable;
import java.nio.ByteBuffer;

// Thin JNI bridge to RecorderX's pure-Rust UI layout and draw-command engine
public final class RustUiBridge {
    public static final int OP_CLEAR = 1;
    public static final int OP_ROUND_RECT = 2;
    public static final int OP_GRADIENT_ROUND_RECT = 3;
    public static final int OP_CIRCLE = 4;
    public static final int OP_LINE = 5;
    public static final int OP_TEXT = 6;
    public static final int OP_CLIP_RECT = 7;
    public static final int OP_RESTORE_CLIP = 8;
    public static final int OP_RADIAL_GLOW = 9;
    public static final int OP_TEXT_WRAP = 10;

    public static final int ALIGN_LEFT = 0;
    public static final int ALIGN_CENTER = 1;
    public static final int ALIGN_RIGHT = 2;

    public static final int WEIGHT_REGULAR = 0;
    public static final int WEIGHT_BOLD = 1;
    public static final int WEIGHT_MONO_BOLD = 2;

    public static final int DRAW_FLAG_NEEDS_NEXT_FRAME = 1 << 30;
    public static final int DRAW_LEN_MASK = DRAW_FLAG_NEEDS_NEXT_FRAME - 1;

    public static final int ACT_SET_CODEC = 1;
    public static final int ACT_SET_ORIENTATION = 2;
    public static final int ACT_SET_RESOLUTION = 3;
    public static final int ACT_SET_FPS = 4;
    public static final int ACT_SET_BITRATE = 5;
    public static final int ACT_SET_BITRATE_MODE = 6;
    public static final int ACT_SET_AUDIO_SOURCE = 7;
    public static final int ACT_SET_AUDIO_QUALITY = 8;
    public static final int ACT_SET_FLOATING_BUBBLE = 9;
    public static final int ACT_SET_BUBBLE_GEAR = 10;
    public static final int ACT_SET_BUBBLE_REC_MODE = 11;
    public static final int ACT_SET_SHOW_TOUCHES = 12;
    public static final int ACT_SET_STATS_OVERLAY = 13;
    public static final int ACT_SET_CAPTURE_MODE = 14;
    public static final int ACT_SET_THEME = 15;
    public static final int ACT_SET_ACCENT = 16;
    public static final int ACT_TAP_RECORD_STOP = 17;
    public static final int ACT_TAP_SELECT_AREA = 18;
    public static final int ACT_TAP_SHIZUKU = 19;
    public static final int ACT_TAP_FACECAM = 20;
    public static final int ACT_TAP_CHANGE_SAVE = 21;
    public static final int ACT_TAP_RESET_SAVE = 22;
    public static final int ACT_TAP_EDIT_NAMING = 23;
    public static final int ACT_TAP_OPEN_RECORDINGS = 24;
    public static final int ACT_TAP_LANGUAGE = 25;
    public static final int ACT_TAP_GUIDE = 26;
    public static final int ACT_TAP_SOURCE = 27;
    public static final int ACT_SET_AUDIO_MIX_BALANCE = 28;
    public static final int ACT_SET_HDR_ENABLED = 29;
    public static final int ACT_SET_COUNTDOWN = 30;
    public static final int ACT_SET_STOP_SCREEN_OFF = 31;
    public static final int ACT_TAP_ABOUT_GITHUB = 32;
    public static final int ACT_TAP_ABOUT_KOFI = 33;
    public static final int ACT_TAP_UPDATE = 34;
    public static final int ACT_DISMISS_UPDATE = 35;

    public static final int STR_COUNT = 111;

    private long handle = 0L;

    public boolean create() {
        if (!NativeRecordingEngine.isAvailable()) {
            return false;
        }
        if (handle == 0L) {
            handle = nativeUiCreate();
        }
        return handle != 0L;
    }

    public boolean isReady() {
        return handle != 0L;
    }

    public void destroy() {
        if (handle != 0L) {
            nativeUiDestroy(handle);
            handle = 0L;
        }
    }

    public void setViewport(float width, float height, float density, float topInset, float bottomInset) {
        if (handle != 0L) {
            nativeUiSetViewport(handle, width, height, density, topInset, bottomInset);
        }
    }

    public void syncState(int[] stateInts) {
        if (handle != 0L && stateInts != null) {
            nativeUiSyncState(handle, stateInts);
        }
    }

    @Nullable
    public int[] onTouch(int action, float x, float y, long eventTimeMs) {
        if (handle == 0L) {
            return null;
        }
        return nativeUiTouch(handle, action, x, y, eventTimeMs);
    }

    public int tickAndDraw(float dtMs, ByteBuffer outDirectBuf) {
        if (handle == 0L || outDirectBuf == null) {
            return 0;
        }
        return nativeUiTickAndDraw(handle, dtMs, outDirectBuf);
    }

    @Nullable
    public int[] getA11yNodes() {
        if (handle == 0L) {
            return null;
        }
        return nativeUiGetA11yNodes(handle);
    }

    @Nullable
    public int[] activateA11yNode(int a11yId) {
        if (handle == 0L) {
            return null;
        }
        return nativeUiActivateA11yNode(handle, a11yId);
    }

    public boolean dismissModal() {
        return handle != 0L && nativeUiDismissModal(handle);
    }

    public void setOverlayNoteHeight(float noteH) {
        if (handle != 0L) {
            nativeUiSetOverlayNoteHeight(handle, noteH);
        }
    }

    public void setAboutMetrics(float bodyH, float thanksH) {
        if (handle != 0L) {
            nativeUiSetAboutMetrics(handle, bodyH, thanksH);
        }
    }

    private static native long nativeUiCreate();

    private static native void nativeUiDestroy(long handle);

    private static native void nativeUiSetViewport(
            long handle,
            float width,
            float height,
            float density,
            float topInset,
            float bottomInset);

    private static native void nativeUiSyncState(long handle, int[] stateInts);

    @Nullable
    private static native int[] nativeUiTouch(long handle, int action, float x, float y, long eventTimeMs);

    private static native int nativeUiTickAndDraw(long handle, float dtMs, ByteBuffer outDirectBuf);

    @Nullable
    private static native int[] nativeUiGetA11yNodes(long handle);

    @Nullable
    private static native int[] nativeUiActivateA11yNode(long handle, int a11yId);

    private static native boolean nativeUiDismissModal(long handle);

    private static native void nativeUiSetAboutMetrics(long handle, float bodyH, float thanksH);
    private static native void nativeUiSetOverlayNoteHeight(long handle, float noteH);
}
