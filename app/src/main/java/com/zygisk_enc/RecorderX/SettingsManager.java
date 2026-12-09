package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaFormat;
import android.util.DisplayMetrics;
import android.view.WindowManager;

public class SettingsManager {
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

    private final SharedPreferences prefs;
    private final Context context;

    public SettingsManager(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void setOrientation(int index) { prefs.edit().putInt(KEY_ORIENTATION, index).apply(); }
    public int getOrientation() { return prefs.getInt(KEY_ORIENTATION, 1); } // 0=Auto, 1=Portrait, 2=Landscape

    public void setResolution(int index) { prefs.edit().putInt(KEY_RESOLUTION, index).apply(); }
    public int getResolution() { return prefs.getInt(KEY_RESOLUTION, 0); }

    public void setBitrate(int index) { prefs.edit().putInt(KEY_BITRATE, index).apply(); }
    public int getBitrate() { return prefs.getInt(KEY_BITRATE, 2); }

    public void setFps(int index) { prefs.edit().putInt(KEY_FPS, index).apply(); }
    public int getFps() { return prefs.getInt(KEY_FPS, 2); }

    public void setAudioSource(int index) { prefs.edit().putInt(KEY_AUDIO_SOURCE, index).apply(); }
    public int getAudioSource() { return prefs.getInt(KEY_AUDIO_SOURCE, 2); }

    public void setCodec(int index) { prefs.edit().putInt(KEY_CODEC, index).apply(); }
    public int getCodec() { return prefs.getInt(KEY_CODEC, 0); }

    public void setBitrateMode(int index) { prefs.edit().putInt(KEY_BITRATE_MODE, index).apply(); }
    public int getBitrateMode() { return prefs.getInt(KEY_BITRATE_MODE, 1); } // 0=VBR, 1=CBR

    public void setAudioQuality(int index) { prefs.edit().putInt(KEY_AUDIO_QUALITY, index).apply(); }
    public int getAudioQuality() { return prefs.getInt(KEY_AUDIO_QUALITY, 1); } // 0=Low, 1=High, 2=Extreme

    public void setFloatingControlEnabled(boolean enabled) { prefs.edit().putBoolean("floating_control", enabled).apply(); }
    public boolean isFloatingControlEnabled() { return prefs.getBoolean("floating_control", false); }

    public void setBubbleMenuVertical(boolean vertical) { prefs.edit().putBoolean("bubble_menu_vertical", vertical).apply(); }
    public boolean isBubbleMenuVertical() { return prefs.getBoolean("bubble_menu_vertical", true); }

    public void setBubbleGearEnabled(boolean enabled) { prefs.edit().putBoolean("bubble_gear", enabled).apply(); }
    public boolean isBubbleGearEnabled() { return prefs.getBoolean("bubble_gear", true); }

    public void setCameraOverlayEnabled(boolean enabled) { prefs.edit().putBoolean("camera_overlay_enabled", enabled).apply(); }
    public boolean isCameraOverlayEnabled() { return prefs.getBoolean("camera_overlay_enabled", false); }

    public void setNamingTemplate(String template) { prefs.edit().putString(KEY_NAMING_TEMPLATE, template).apply(); }
    
    public String getRawNamingTemplate() {
        return prefs.getString(KEY_NAMING_TEMPLATE, "");
    }

    public String getNamingTemplate() { 
        String template = prefs.getString(KEY_NAMING_TEMPLATE, ""); 
        if (template == null || template.trim().isEmpty()) {
            return "RecorderX_{timestamp}";
        }
        return template;
    }

    public int getResolutionWidth() {
        return isLandscapeCapture() ? makeEven(longEdge()) : makeEven(shortEdge());
    }

    public int getResolutionHeight() {
        return isLandscapeCapture() ? makeEven(shortEdge()) : makeEven(longEdge());
    }

    private boolean isLandscapeCapture() {
        int orientPref = getOrientation();
        if (orientPref == 1) return false;
        if (orientPref == 2) return true;
        return isDeviceLandscape(context);
    }

    // Use app context so LocaleManager cannot freeze display rotation
    static boolean isDeviceLandscape(Context ctx) {
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        android.hardware.display.DisplayManager dm =
                (android.hardware.display.DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            android.view.Display display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (display != null) {
                android.view.Display.Mode mode = display.getMode();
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
        android.hardware.display.DisplayManager dm =
                (android.hardware.display.DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            android.view.Display display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (display != null) {
                android.view.Display.Mode mode = display.getMode();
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

    // Preset names the short edge; long edge follows the screen to avoid black bars
    private int shortEdge() {
        DisplayMetrics dm = getMetrics();
        int screenShort = Math.min(dm.widthPixels, dm.heightPixels);
        switch (getResolution()) {
            case 1: return 2160;
            case 2: return 1440;
            case 3: return Math.min(1080, screenShort);
            case 4: return Math.min(720, screenShort);
            case 5: return Math.min(480, screenShort);
            default: return screenShort;
        }
    }

    private int longEdge() {
        DisplayMetrics dm = getMetrics();
        int screenShort = Math.max(1, Math.min(dm.widthPixels, dm.heightPixels));
        int screenLong = Math.max(dm.widthPixels, dm.heightPixels);
        return Math.round(shortEdge() * (float) screenLong / screenShort);
    }

    // Round to even here; the encoder's own alignment is queried when configuring
    private int makeEven(int value) {
        return value & ~1;
    }

    private DisplayMetrics getMetrics() {
        DisplayMetrics metrics = new DisplayMetrics();
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(metrics);
        }
        return metrics;
    }

    public int getBitrateValue() {
        int[] bitrates = {2000000, 4000000, 8000000, 12000000, 20000000, 40000000};
        int idx = getBitrate();
        return (idx >= 0 && idx < bitrates.length) ? bitrates[idx] : 8000000;
    }

    public int getFpsValue() {
        int[] fpsOptions = {24, 30, 60, 90, 120};
        int idx = getFps();
        return (idx >= 0 && idx < fpsOptions.length) ? fpsOptions[idx] : 60;
    }

    public String getVideoMimeType() {
        switch (getCodec()) {
            case 1: return MediaFormat.MIMETYPE_VIDEO_HEVC;
            case 2:
            case 3: return MediaFormat.MIMETYPE_VIDEO_AV1;
            default: return MediaFormat.MIMETYPE_VIDEO_AVC;
        }
    }

    public boolean isSoftwareCodecAllowed() { return getCodec() == 3; }
}
