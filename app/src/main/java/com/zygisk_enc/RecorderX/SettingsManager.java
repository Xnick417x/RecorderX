package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class SettingsManager {
    static final String TIMESTAMP_TOKEN = "{timestamp}";
    private static final String PREFS_NAME = "recorderx_settings";
    private static final String KEY_RESOLUTION = "resolution";
    private static final String KEY_BITRATE = "bitrate";
    private static final String KEY_FPS = "fps";
    private static final String KEY_AUDIO_SOURCE = "audio_source";
    private static final String KEY_CODEC = "video_codec";
    private static final String KEY_BITRATE_MODE = "bitrate_mode";
    private static final String KEY_AUDIO_QUALITY = "audio_quality";
    private static final String KEY_NAMING_TEMPLATE = "naming_template";
    private static final String KEY_ORIENTATION = "orientation";
    private static final String KEY_SAVE_TREE_URI = "save_tree_uri";
    private static final String KEY_SAVE_DISPLAY_PATH = "save_display_path";
    public static final int FPS_DYNAMIC_INDEX = 5;
    public static final int BITRATE_DYNAMIC_INDEX = 6;
    private static Boolean hardwareAv1Encoder;
    public static final int BUBBLE_REC_VISIBLE = 0;
    public static final int BUBBLE_REC_AUTO_HIDE = 1;
    public static final int BUBBLE_REC_INVISIBLE_TAP = 2;
    public static final int CAPTURE_MODE_FULL = 0;
    public static final int CAPTURE_MODE_SINGLE_APP = 1;
    public static final int CAPTURE_MODE_CUSTOM_AREA = 2;
    private static final int[] FPS_OPTIONS = {24, 30, 60, 90, 120};
    private static final int[] BITRATE_OPTIONS = {4000000, 8000000, 12000000, 18000000, 24000000, 32000000};

    private final SharedPreferences prefs;
    private final Context context;

    public SettingsManager(Context context) {
        Context appContext = context.getApplicationContext();
        this.context = appContext != null ? appContext : context;
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void setOrientation(int index) { prefs.edit().putInt(KEY_ORIENTATION, index).apply(); }
    public int getOrientation() { return prefs.getInt(KEY_ORIENTATION, 1); } // 0=Auto, 1=Portrait, 2=Landscape

    public void setResolution(int index) { prefs.edit().putInt(KEY_RESOLUTION, index).apply(); }
    public int getResolution() { return prefs.getInt(KEY_RESOLUTION, 0); }

    public void setBitrate(int index) { prefs.edit().putInt(KEY_BITRATE, index).apply(); }
    public int getBitrate() {
        int val = prefs.getInt(KEY_BITRATE, 2);
        return (val >= 0 && val <= BITRATE_DYNAMIC_INDEX) ? val : 2;
    }

    public void setFps(int index) { prefs.edit().putInt(KEY_FPS, index).apply(); }
    public int getFps() {
        int val = prefs.getInt(KEY_FPS, 2);
        return (val >= 0 && val <= FPS_DYNAMIC_INDEX) ? val : 2;
    }

    public boolean isDynamicFps() {
        return getFps() == FPS_DYNAMIC_INDEX;
    }

    public boolean isDynamicBitrate() {
        return getBitrate() == BITRATE_DYNAMIC_INDEX;
    }

    public void setAudioSource(int index) { prefs.edit().putInt(KEY_AUDIO_SOURCE, index).apply(); }
    public int getAudioSource() { return prefs.getInt(KEY_AUDIO_SOURCE, 2); }

    public void setCodec(int index) { prefs.edit().putInt(KEY_CODEC, index).apply(); }
    public int getCodec() { return prefs.getInt(KEY_CODEC, 0); }

    public void setBitrateMode(int index) { prefs.edit().putInt(KEY_BITRATE_MODE, index).apply(); }
    public int getBitrateMode() { return prefs.getInt(KEY_BITRATE_MODE, 0); } // 0=VBR, 1=CBR

    public void setAudioQuality(int index) { prefs.edit().putInt(KEY_AUDIO_QUALITY, index).apply(); }
    public int getAudioQuality() { return prefs.getInt(KEY_AUDIO_QUALITY, 1); } // 0=Low, 1=High, 2=Extreme

    public void setFloatingControlEnabled(boolean enabled) { prefs.edit().putBoolean("floating_control", enabled).apply(); }
    public boolean isFloatingControlEnabled() { return prefs.getBoolean("floating_control", false); }

    public void setBubbleMenuVertical(boolean vertical) { prefs.edit().putBoolean("bubble_menu_vertical", vertical).apply(); }
    public boolean isBubbleMenuVertical() { return prefs.getBoolean("bubble_menu_vertical", true); }

    public void setBubbleGearEnabled(boolean enabled) { prefs.edit().putBoolean("bubble_gear", enabled).apply(); }
    public boolean isBubbleGearEnabled() { return prefs.getBoolean("bubble_gear", true); }

    public void setBubbleRecordingMode(int mode) {
        int clamped = Math.max(BUBBLE_REC_VISIBLE, Math.min(BUBBLE_REC_INVISIBLE_TAP, mode));
        prefs.edit().putInt("bubble_recording_mode", clamped).apply();
    }

    public int getBubbleRecordingMode() {
        int val = prefs.getInt("bubble_recording_mode", BUBBLE_REC_VISIBLE);
        return (val >= BUBBLE_REC_VISIBLE && val <= BUBBLE_REC_INVISIBLE_TAP) ? val : BUBBLE_REC_VISIBLE;
    }

    public void setCameraOverlayEnabled(boolean enabled) { prefs.edit().putBoolean("camera_overlay_enabled", enabled).apply(); }
    public boolean isCameraOverlayEnabled() { return prefs.getBoolean("camera_overlay_enabled", false); }

    public void setShizukuEnabled(boolean enabled) { prefs.edit().putBoolean("shizuku_enabled", enabled).apply(); }
    public boolean isShizukuEnabled() { return prefs.getBoolean("shizuku_enabled", false); }

    public void setShizukuDisconnectedByUser(boolean disconnected) {
        prefs.edit().putBoolean("shizuku_user_disconnected", disconnected).apply();
    }

    public boolean isShizukuDisconnectedByUser() {
        return prefs.getBoolean("shizuku_user_disconnected", false);
    }

    public void setShowTouchesEnabled(boolean enabled) { prefs.edit().putBoolean("show_touches_enabled", enabled).apply(); }
    public boolean isShowTouchesEnabled() { return prefs.getBoolean("show_touches_enabled", false); }

    public void setStatsOverlayEnabled(boolean enabled) { prefs.edit().putBoolean("stats_overlay_enabled", enabled).apply(); }
    public boolean isStatsOverlayEnabled() { return prefs.getBoolean("stats_overlay_enabled", false); }

    public void setAudioMixBalance(int balance) {
        int clamped = Math.max(0, Math.min(2, balance));
        prefs.edit().putInt("audio_mix_balance", clamped).apply();
    }

    public int getAudioMixBalance() {
        int val = prefs.getInt("audio_mix_balance", 0);
        return (val >= 0 && val <= 2) ? val : 0;
    }

    public void setHdrEnabled(boolean enabled) { prefs.edit().putBoolean("hdr_enabled", enabled).apply(); }
    public boolean isHdrEnabled() { return prefs.getBoolean("hdr_enabled", false); }

    public void setCountdownMode(int mode) {
        int clamped = Math.max(0, Math.min(2, mode));
        prefs.edit().putInt("countdown_mode", clamped).apply();
    }

    public int getCountdownMode() {
        int val = prefs.getInt("countdown_mode", 0);
        return (val >= 0 && val <= 2) ? val : 0;
    }

    public int getCountdownSeconds() {
        int mode = getCountdownMode();
        if (mode == 1) return 3;
        if (mode == 2) return 5;
        return 0;
    }

    public void setStopOnScreenOff(boolean enabled) { prefs.edit().putBoolean("stop_on_screen_off", enabled).apply(); }
    public boolean isStopOnScreenOff() { return prefs.getBoolean("stop_on_screen_off", false); }

    public void setCaptureMode(int mode) {
        int clamped = Math.max(CAPTURE_MODE_FULL, Math.min(CAPTURE_MODE_CUSTOM_AREA, mode));
        prefs.edit().putInt("capture_mode", clamped).apply();
    }

    public int getCaptureMode() {
        int val = prefs.getInt("capture_mode", CAPTURE_MODE_FULL);
        return (val >= CAPTURE_MODE_FULL && val <= CAPTURE_MODE_CUSTOM_AREA) ? val : CAPTURE_MODE_FULL;
    }

    public void setCropAreaNormalized(RectF rect) {
        if (rect == null) return;
        float left = Math.max(0f, Math.min(0.9f, rect.left));
        float top = Math.max(0f, Math.min(0.9f, rect.top));
        float right = Math.max(left + 0.1f, Math.min(1f, rect.right));
        float bottom = Math.max(top + 0.1f, Math.min(1f, rect.bottom));
        prefs.edit()
                .putFloat("crop_left", left)
                .putFloat("crop_top", top)
                .putFloat("crop_right", right)
                .putFloat("crop_bottom", bottom)
                .apply();
    }

    public RectF getCropAreaNormalized() {
        float left = prefs.getFloat("crop_left", 0.15f);
        float top = prefs.getFloat("crop_top", 0.20f);
        float right = prefs.getFloat("crop_right", 0.85f);
        float bottom = prefs.getFloat("crop_bottom", 0.70f);
        if (right - left < 0.1f || bottom - top < 0.1f) {
            return new RectF(0.15f, 0.20f, 0.85f, 0.70f);
        }
        return new RectF(left, top, right, bottom);
    }

    public int[] getCropAreaDimensions(int widthAlignment, int heightAlignment) {
        android.graphics.Point screen = getDisplaySize(context);
        RectF norm = getCropAreaNormalized();
        int[] nativeDims = NativeRecordingEngine.resolveCropDimensions(
                screen.x, screen.y, norm.left, norm.top, norm.right, norm.bottom, widthAlignment, heightAlignment);
        if (nativeDims != null && nativeDims.length >= 2) {
            return nativeDims;
        }
        int rawW = Math.max(176, Math.round(screen.x * norm.width()));
        int rawH = Math.max(176, Math.round(screen.y * norm.height()));
        int alignedW = Math.max(176, alignDimension(rawW, Math.max(2, widthAlignment)));
        int alignedH = Math.max(176, alignDimension(rawH, Math.max(2, heightAlignment)));
        return new int[]{alignedW, alignedH};
    }

    public Intent createCaptureIntent(MediaProjectionManager projectionManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            int mode = getCaptureMode();
            MediaProjectionConfig config = (mode == CAPTURE_MODE_SINGLE_APP)
                    ? MediaProjectionConfig.createConfigForUserChoice()
                    : MediaProjectionConfig.createConfigForDefaultDisplay();
            return projectionManager.createScreenCaptureIntent(config);
        }
        return projectionManager.createScreenCaptureIntent();
    }

    public void setNamingTemplate(String template) { prefs.edit().putString(KEY_NAMING_TEMPLATE, template).apply(); }

    public void setCustomSaveLocation(@NonNull Uri treeUri, @NonNull String displayPath) {
        prefs.edit()
                .putString(KEY_SAVE_TREE_URI, treeUri.toString())
                .putString(KEY_SAVE_DISPLAY_PATH, displayPath)
                .apply();
    }

    public void clearCustomSaveLocation() {
        prefs.edit()
                .remove(KEY_SAVE_TREE_URI)
                .remove(KEY_SAVE_DISPLAY_PATH)
                .apply();
    }

    @Nullable
    public Uri getCustomSaveTreeUri() {
        String raw = prefs.getString(KEY_SAVE_TREE_URI, null);
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(raw);
            if (RecordingStorageHelper.hasPersistedTreePermission(context, uri)) {
                return uri;
            }
        } catch (Exception ignored) {}
        return null;
    }

    public boolean hasCustomSaveLocation() {
        return getCustomSaveTreeUri() != null;
    }

    @NonNull
    public String getSaveDirectoryDisplayPath() {
        if (getCustomSaveTreeUri() != null) {
            String saved = prefs.getString(KEY_SAVE_DISPLAY_PATH, null);
            if (saved != null && !saved.trim().isEmpty()) {
                return saved;
            }
        }
        return RecordingStorageHelper.DEFAULT_DISPLAY_PATH;
    }
    
    public String getRawNamingTemplate() {
        return prefs.getString(KEY_NAMING_TEMPLATE, "");
    }

    public String getNamingTemplate() { 
        String template = prefs.getString(KEY_NAMING_TEMPLATE, ""); 
        if (template == null || template.trim().isEmpty()) {
            return "RecorderX_" + TIMESTAMP_TOKEN;
        }
        return template;
    }

    public int getResolutionWidth() {
        return getResolutionDimensions(getResolution(), 2, 2)[0];
    }

    public int getResolutionHeight() {
        return getResolutionDimensions(getResolution(), 2, 2)[1];
    }

    public int[] getResolutionDimensions(int resolutionIndex, int widthAlignment, int heightAlignment) {
        int[] bounds = getScreenPixelBounds();
        boolean isLandscape = isLandscapeSelected();
        int[] nativeDims = NativeRecordingEngine.resolveResolution(
                bounds[0], bounds[1], resolutionIndex, isLandscape, widthAlignment, heightAlignment);
        if (nativeDims != null && nativeDims.length >= 2) {
            return nativeDims;
        }
        int shortSide = Math.min(bounds[0], bounds[1]);
        int longSide = Math.max(bounds[0], bounds[1]);

        int presetShort;
        switch (resolutionIndex) {
            case 1: presetShort = 2160; break; // 4K
            case 2: presetShort = 1440; break; // 2K
            case 3: presetShort = 1080; break; // 1080p
            case 4: presetShort = 720; break;  // 720p
            case 5: presetShort = 480; break;  // 480p
            default: presetShort = shortSide; break; // Native
        }

        // Preserve device aspect ratio for presets without capping below native screen size
        int targetShort = presetShort;
        int targetLong = (resolutionIndex >= 1 && resolutionIndex <= 5)
                ? (int) Math.round(((double) targetShort * longSide) / shortSide)
                : longSide;

        int rawWidth = isLandscape ? targetLong : targetShort;
        int rawHeight = isLandscape ? targetShort : targetLong;

        int alignedW = alignDimension(rawWidth, Math.max(2, widthAlignment));
        int alignedH = alignDimension(rawHeight, Math.max(2, heightAlignment));
        return new int[]{alignedW, alignedH};
    }

    // Shrinks a size to what software AV1 accepts when no hardware AV1 encoder will be used
    public int[] fitToSelectedCodec(int[] dims) {
        int codec = getCodec();
        if (codec != 3 && (codec != 2 || hasHardwareAv1Encoder())) {
            return dims;
        }
        int shortSide = Math.min(dims[0], dims[1]);
        int longSide = Math.max(dims[0], dims[1]);
        double scale = Math.min(1.0, Math.min(1080.0 / shortSide, 1920.0 / longSide));
        if (scale >= 1.0) {
            return dims;
        }
        return new int[]{
                (int) Math.round(dims[0] * scale) / 2 * 2,
                (int) Math.round(dims[1] * scale) / 2 * 2};
    }

    private static boolean hasHardwareAv1Encoder() {
        if (hardwareAv1Encoder == null) {
            boolean found = false;
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!info.isEncoder() || !info.isHardwareAccelerated()) continue;
                for (String type : info.getSupportedTypes()) {
                    found |= MediaFormat.MIMETYPE_VIDEO_AV1.equalsIgnoreCase(type);
                }
            }
            hardwareAv1Encoder = found;
        }
        return hardwareAv1Encoder;
    }

    private boolean isLandscapeSelected() {
        int orientPref = getOrientation();
        if (orientPref == 1) return false;
        if (orientPref == 2) return true;
        return isDeviceLandscape(context);
    }

    // Use app context so LocaleManager cannot freeze display rotation
    static boolean isDeviceLandscape(Context ctx) {
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) {
                Display.Mode mode = display.getMode();
                boolean naturalLandscape = mode.getPhysicalWidth() > mode.getPhysicalHeight();
                int rot = display.getRotation();
                boolean rotated90 = (rot == android.view.Surface.ROTATION_90
                        || rot == android.view.Surface.ROTATION_270);
                return naturalLandscape ^ rotated90;
            }
        }
        return appCtx.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    static android.graphics.Point getDisplaySize(Context ctx) {
        android.graphics.Point size = new android.graphics.Point();
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) {
                Display.Mode mode = display.getMode();
                int shortSide = Math.min(mode.getPhysicalWidth(), mode.getPhysicalHeight());
                int longSide = Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight());
                boolean landscape = isDeviceLandscape(appCtx);
                size.x = landscape ? longSide : shortSide;
                size.y = landscape ? shortSide : longSide;
                return size;
            }
        }
        WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            wm.getDefaultDisplay().getRealSize(size);
        }
        return size;
    }

    private int alignDimension(int value, int alignment) {
        int aligned = ((value + (alignment / 2)) / alignment) * alignment;
        if (aligned <= 0) {
            aligned = alignment;
        }
        return aligned;
    }

    private Display getDefaultDisplay() {
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (display != null) return display;
        }
        WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
        return wm != null ? wm.getDefaultDisplay() : null;
    }

    private int[] getScreenPixelBounds() {
        int w = 0;
        int h = 0;
        Display display = getDefaultDisplay();
        if (display != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Display.Mode mode = display.getMode();
                if (mode != null) {
                    w = mode.getPhysicalWidth();
                    h = mode.getPhysicalHeight();
                }
            }
            if (w <= 0 || h <= 0) {
                DisplayMetrics metrics = new DisplayMetrics();
                display.getRealMetrics(metrics);
                w = metrics.widthPixels;
                h = metrics.heightPixels;
            }
        }
        if (w <= 0 || h <= 0) {
            return new int[]{1080, 1920};
        }
        return new int[]{w, h};
    }

    public int getBitrateValue() {
        int idx = getBitrate();
        return (idx >= 0 && idx < BITRATE_OPTIONS.length) ? BITRATE_OPTIONS[idx] : 12000000;
    }

    public int getDynamicMaxFps() {
        int maxFps = 0;
        Display display = getDefaultDisplay();
        if (display != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Display.Mode[] modes = display.getSupportedModes();
                if (modes != null) {
                    for (Display.Mode mode : modes) {
                        if (mode != null) {
                            int hz = Math.round(mode.getRefreshRate());
                            if (hz > maxFps) {
                                maxFps = hz;
                            }
                        }
                    }
                }
                Display.Mode activeMode = display.getMode();
                if (activeMode != null) {
                    int activeHz = Math.round(activeMode.getRefreshRate());
                    if (activeHz > maxFps) {
                        maxFps = activeHz;
                    }
                }
            }
            int refreshHz = Math.round(display.getRefreshRate());
            if (refreshHz > maxFps) {
                maxFps = refreshHz;
            }
        }
        return (maxFps >= 24 && maxFps <= 240) ? maxFps : 60;
    }

    public int getFpsValue() {
        int idx = getFps();
        if (idx == FPS_DYNAMIC_INDEX) {
            return getDynamicMaxFps();
        }
        return (idx >= 0 && idx < FPS_OPTIONS.length) ? FPS_OPTIONS[idx] : 60;
    }

    public String getVideoMimeType() {
        switch (getCodec()) {
            case 1: return MediaFormat.MIMETYPE_VIDEO_HEVC;
            case 2:
            case 3: return MediaFormat.MIMETYPE_VIDEO_AV1;
            default: return MediaFormat.MIMETYPE_VIDEO_AVC;
        }
    }

    public boolean isSoftwareAv1Selected() {
        return getCodec() == 3;
    }
}
