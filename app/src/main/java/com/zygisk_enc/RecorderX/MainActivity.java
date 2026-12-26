package com.zygisk_enc.RecorderX;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// Unified thin Android OS shell hosting RecorderX's custom Rust UI
public class MainActivity extends AppCompatActivity {
    private static final String TAG = "RecorderX_Main";
    private static final String URL_GITHUB = "https://github.com/Xnick417x/RecorderX";
    private static final String URL_KOFI = "https://ko-fi.com/xnick417x";
    private static final int SCREEN_CAPTURE_REQUEST_CODE = 1001;
    private static final int PERMISSION_REQUEST_CODE = 1002;
    private static final int SAF_TREE_REQUEST_CODE = 1003;
    private static final int STARTUP_PERMISSION_REQUEST_CODE = 1004;

    private static volatile boolean sIsActivityVisible = false;
    private static WeakReference<MainActivity> sActiveRef = new WeakReference<>(null);

    public static boolean isActivityVisible() {
        return sIsActivityVisible;
    }

    public static void finishIfOpen() {
        MainActivity act = sActiveRef.get();
        if (act != null && !act.isFinishing() && !act.isDestroyed()) {
            act.runOnUiThread(() -> {
                if (!act.isFinishing() && !act.isDestroyed()) {
                    act.finish();
                }
            });
        }
    }

    private SettingsManager settings;
    private MediaProjectionManager projectionManager;
    private FeatureSettingsUiHelper featureHelper;
    private RustUiView rustUiView;
    private UpdateBanner updateBanner;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Dialog> openDialogs = new ArrayList<>();
    private final int[] stateInts = new int[24];

    private boolean isRecordingState = false;
    private final RecorderService.RecordingStateListener stateListener = recording -> {
        isRecordingState = recording;
        runOnUiThread(() -> {
            syncRustUi();
            if (recording) {
                startTimerTicker();
            } else {
                stopTimerTicker();
            }
        });
    };

    private final Runnable timerTicker = new Runnable() {
        @Override
        public void run() {
            if (!isRecordingState || isFinishing() || isDestroyed()) {
                return;
            }
            updateLiveTimerString();
            if (rustUiView != null) {
                rustUiView.invalidate();
            }
            mainHandler.postDelayed(this, 500L);
        }
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sActiveRef = new WeakReference<>(this);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        settings = new SettingsManager(this);
        RecordingRecoveryHelper.recoverIfNeeded(this);
        projectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        featureHelper = new FeatureSettingsUiHelper(this, settings);
        featureHelper.init(this::syncRustUi);
        updateBanner = new UpdateBanner(this, this::syncRustUi);

        rustUiView = new RustUiView(this);
        rustUiView.setId(View.generateViewId());
        rustUiView.setActionListener(this::handleUiAction);
        setContentView(rustUiView);

        ViewCompat.setOnApplyWindowInsetsListener(rustUiView, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets sides = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            rustUiView.setInsets(sides.left, sys.top, sides.right, sys.bottom);
            return insets;
        });

        populateStaticStrings();
        isRecordingState = RecorderService.isRecording();
        RecorderService.registerStateListener(stateListener);
        syncRustUi();
        requestStartupPermissionsIfNeeded();
    }

    private void requestStartupPermissionsIfNeeded() {
        List<String> needed = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), STARTUP_PERMISSION_REQUEST_CODE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        sIsActivityVisible = true;
        isRecordingState = RecorderService.isRecording();
        featureHelper.onResume();
        syncRustUi();
        if (settings.isFloatingControlEnabled()) {
            RecorderService.syncFloatingBubble(this, true);
        }
        if (isRecordingState) {
            startTimerTicker();
        }
        updateBanner.askWhenDue();
    }

    @Override
    protected void onPause() {
        super.onPause();
        sIsActivityVisible = false;
        stopTimerTicker();
    }

    @Override
    protected void onDestroy() {
        sIsActivityVisible = false;
        stopTimerTicker();
        RecorderService.unregisterStateListener(stateListener);
        featureHelper.onDestroy();
        updateBanner.cancelTimer();
        dismissAllDialogs();
        if (rustUiView != null) {
            rustUiView.release();
        }
        if (sActiveRef.get() == this) {
            sActiveRef = new WeakReference<>(null);
        }
        super.onDestroy();
    }

    private void startTimerTicker() {
        stopTimerTicker();
        mainHandler.post(timerTicker);
    }

    private void stopTimerTicker() {
        mainHandler.removeCallbacks(timerTicker);
    }

    private void updateLiveTimerString() {
        RecorderService svc = RecorderService.getInstance();
        long ms = (svc != null && RecorderService.isRecording()) ? svc.getActiveRecordingDurationMs() : 0L;
        long totalSecs = Math.max(0L, ms / 1000L);
        long mins = totalSecs / 60L;
        long secs = totalSecs % 60L;
        rustUiView.setString(88, String.format(Locale.US, "%02d:%02d", mins, secs));
    }

    private String safeArrayItem(String[] arr, int idx, String fallback) {
        if (arr != null && idx >= 0 && idx < arr.length && arr[idx] != null && !arr[idx].isEmpty()) {
            return arr[idx];
        }
        return fallback;
    }

    private void populateStaticStrings() {
        String[] captureModes = getResources().getStringArray(R.array.capture_mode_options);
        String[] orientOpts = getResources().getStringArray(R.array.orientation_options);
        String[] resOpts = getResources().getStringArray(R.array.resolution_options);
        String[] fpsOpts = getResources().getStringArray(R.array.fps_options);
        String[] brOpts = getResources().getStringArray(R.array.bitrate_options);
        String[] brModeOpts = getResources().getStringArray(R.array.bitrate_mode_options);
        String[] audioOpts = getResources().getStringArray(R.array.audio_options);
        String[] audioQualOpts = getResources().getStringArray(R.array.audio_quality_options);
        String[] bubbleRecModes = getResources().getStringArray(R.array.bubble_rec_mode_options);
        String dynLabel = getString(R.string.option_dyn);

        rustUiView.setString(0, getString(R.string.header_brand_title));
        rustUiView.setString(2, getString(R.string.widget_btn_last));
        rustUiView.setString(3, getString(R.string.btn_lang_short));
        rustUiView.setString(4, getString(R.string.btn_guide));
        rustUiView.setString(5, getString(R.string.btn_view_source));

        rustUiView.setString(6, getString(R.string.header_appearance));
        rustUiView.setString(7, getString(R.string.theme_amoled));
        rustUiView.setString(8, getString(R.string.theme_frost));
        rustUiView.setString(9, getString(R.string.theme_slate));
        rustUiView.setString(10, getString(R.string.accent_color_label));

        rustUiView.setString(11, getString(R.string.header_capture_controls));
        rustUiView.setString(12, getString(R.string.capture_mode_label));
        rustUiView.setString(13, safeArrayItem(captureModes, 0, "FULL"));
        rustUiView.setString(14, safeArrayItem(captureModes, 1, "APP"));
        rustUiView.setString(15, safeArrayItem(captureModes, 2, "AREA"));
        rustUiView.setString(17, getString(R.string.crop_area_btn_select));
        rustUiView.setString(18, getString(R.string.floating_controls_label));
        rustUiView.setString(19, getString(R.string.bubble_gear_label));

        rustUiView.setString(20, getString(R.string.header_video_subsystem));
        rustUiView.setString(21, getString(R.string.video_codec_label));
        rustUiView.setString(22, "H.264");
        rustUiView.setString(23, "H.265");
        rustUiView.setString(24, "AV1");
        rustUiView.setString(25, getString(R.string.codec_av1_sw));
        rustUiView.setString(26, getString(R.string.orientation_label));
        rustUiView.setString(27, safeArrayItem(orientOpts, 0, "AUTO"));
        rustUiView.setString(28, safeArrayItem(orientOpts, 1, "PORT"));
        rustUiView.setString(29, safeArrayItem(orientOpts, 2, "LAND"));
        rustUiView.setString(30, getString(R.string.resolution_label));
        rustUiView.setString(31, safeArrayItem(resOpts, 0, "NATIVE"));
        rustUiView.setString(32, safeArrayItem(resOpts, 1, "4K"));
        rustUiView.setString(33, safeArrayItem(resOpts, 2, "2K"));
        rustUiView.setString(34, safeArrayItem(resOpts, 3, "FHD"));
        rustUiView.setString(35, safeArrayItem(resOpts, 4, "HD"));
        rustUiView.setString(36, safeArrayItem(resOpts, 5, "480"));
        rustUiView.setString(37, getString(R.string.fps_label));
        rustUiView.setString(38, safeArrayItem(fpsOpts, 0, "24"));
        rustUiView.setString(39, safeArrayItem(fpsOpts, 1, "30"));
        rustUiView.setString(40, safeArrayItem(fpsOpts, 2, "60"));
        rustUiView.setString(41, safeArrayItem(fpsOpts, 3, "90"));
        rustUiView.setString(42, safeArrayItem(fpsOpts, 4, "120"));
        rustUiView.setString(43, safeArrayItem(fpsOpts, 5, dynLabel));
        rustUiView.setString(44, getString(R.string.bitrate_label));
        rustUiView.setString(45, safeArrayItem(brOpts, 0, "4M"));
        rustUiView.setString(46, safeArrayItem(brOpts, 1, "8M"));
        rustUiView.setString(47, safeArrayItem(brOpts, 2, "12M"));
        rustUiView.setString(48, safeArrayItem(brOpts, 3, "18M"));
        rustUiView.setString(49, safeArrayItem(brOpts, 4, "24M"));
        rustUiView.setString(50, safeArrayItem(brOpts, 5, "32M"));
        rustUiView.setString(51, safeArrayItem(brOpts, 6, dynLabel));
        rustUiView.setString(52, getString(R.string.bitrate_mode_label));
        rustUiView.setString(53, safeArrayItem(brModeOpts, 0, "VBR"));
        rustUiView.setString(54, safeArrayItem(brModeOpts, 1, "CBR"));

        rustUiView.setString(55, getString(R.string.header_audio_subsystem));
        rustUiView.setString(56, getString(R.string.audio_source_label));
        rustUiView.setString(57, safeArrayItem(audioOpts, 0, "OFF"));
        rustUiView.setString(58, safeArrayItem(audioOpts, 1, "MIC"));
        rustUiView.setString(59, safeArrayItem(audioOpts, 2, "SYS"));
        rustUiView.setString(60, safeArrayItem(audioOpts, 3, "SYS+MIC"));
        rustUiView.setString(61, getString(R.string.audio_quality_label));
        rustUiView.setString(62, safeArrayItem(audioQualOpts, 0, "LOW"));
        rustUiView.setString(63, safeArrayItem(audioQualOpts, 1, "MID"));
        rustUiView.setString(64, safeArrayItem(audioQualOpts, 2, "MAX"));

        rustUiView.setString(65, getString(R.string.header_storage_naming));
        rustUiView.setString(66, getString(R.string.naming_template_label));
        rustUiView.setString(68, getString(R.string.btn_edit));
        rustUiView.setString(69, getString(R.string.save_location_label));
        rustUiView.setString(71, getString(R.string.btn_change_location));
        rustUiView.setString(72, getString(R.string.btn_reset));

        rustUiView.setString(73, getString(R.string.header_extras_subsystem));
        rustUiView.setString(74, getString(R.string.shizuku_label));
        rustUiView.setString(77, getString(R.string.show_touches_label));
        rustUiView.setString(78, getString(R.string.facecam_customize_label));
        rustUiView.setString(80, getString(R.string.facecam_customize_btn));
        rustUiView.setString(81, getString(R.string.bubble_rec_mode_label));
        rustUiView.setString(82, safeArrayItem(bubbleRecModes, 0, "VISIBLE"));
        rustUiView.setString(83, safeArrayItem(bubbleRecModes, 1, "HIDE"));
        rustUiView.setString(84, safeArrayItem(bubbleRecModes, 2, "GHOST"));
        rustUiView.setString(85, getString(R.string.stats_overlay_label));

        rustUiView.setString(86, getString(R.string.start_recording));
        rustUiView.setString(87, getString(R.string.stop_recording));
        rustUiView.setString(89, getString(R.string.rust_engine_badge));
        rustUiView.setString(90, getString(R.string.audio_mix_balance_label));
        rustUiView.setString(91, getString(R.string.audio_mix_game));
        rustUiView.setString(92, getString(R.string.audio_mix_balanced));
        rustUiView.setString(93, getString(R.string.audio_mix_voice));
        rustUiView.setString(94, getString(R.string.hdr_video_label));
        rustUiView.setString(95, getString(R.string.countdown_label));
        rustUiView.setString(96, getString(R.string.countdown_off));
        rustUiView.setString(97, getString(R.string.countdown_3s));
        rustUiView.setString(98, getString(R.string.countdown_5s));
        rustUiView.setString(99, getString(R.string.stop_screen_off_label));
        rustUiView.setString(100, getString(R.string.btn_about));
        rustUiView.setString(101, getString(R.string.about_title));
        rustUiView.setString(102, getString(R.string.whats_new_version));
        rustUiView.setString(103, getString(R.string.about_body));
        rustUiView.setString(104, getString(R.string.about_thanks));
        rustUiView.setString(105, getString(R.string.about_btn_github));
        rustUiView.setString(106, getString(R.string.about_btn_kofi));
        rustUiView.setString(107, getString(R.string.about_btn_close));
        rustUiView.setString(108, getString(R.string.update_banner_title));
        rustUiView.setString(109, getString(R.string.update_banner_hint));
        rustUiView.setString(110, getString(R.string.stats_overlay_note));
    }

    private void syncRustUi() {
        if (rustUiView == null) return;

        stateInts[0] = settings.getCodec();
        stateInts[1] = settings.getOrientation();
        stateInts[2] = settings.getResolution();
        stateInts[3] = settings.getFps();
        stateInts[4] = settings.getBitrate();
        stateInts[5] = settings.getBitrateMode();
        stateInts[6] = settings.getAudioSource();
        stateInts[7] = settings.getAudioQuality();
        stateInts[8] = settings.isFloatingControlEnabled() ? 1 : 0;
        stateInts[9] = settings.isBubbleGearEnabled() ? 1 : 0;
        stateInts[10] = settings.getBubbleRecordingMode();
        stateInts[11] = settings.isShowTouchesEnabled() ? 1 : 0;
        stateInts[12] = settings.isStatsOverlayEnabled() ? 1 : 0;
        stateInts[13] = settings.getCaptureMode();
        stateInts[14] = settings.hasCustomSaveLocation() ? 1 : 0;
        stateInts[15] = isRecordingState ? 1 : 0;
        stateInts[16] = GlassStyleHelper.getUiTheme(this);
        stateInts[17] = GlassStyleHelper.getActiveAccentIndex(this);
        stateInts[18] = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 1 : 0;
        stateInts[19] = settings.getAudioMixBalance();
        stateInts[20] = settings.isHdrEnabled() ? 1 : 0;
        stateInts[21] = settings.getCountdownMode();
        stateInts[22] = settings.isStopOnScreenOff() ? 1 : 0;
        stateInts[23] = updateBanner.isShown() ? 1 : 0;

        rustUiView.setString(1, buildLiveSpecText());
        int[] cropDims = settings.getCropAreaDimensions(2, 2);
        rustUiView.setString(16, cropDims[0] + " × " + cropDims[1] + " px");
        rustUiView.setString(67, localizeNamingToken(settings.getNamingTemplate()));
        rustUiView.setString(70, settings.getSaveDirectoryDisplayPath());
        rustUiView.setString(75, ShizukuHelper.getStatusText(this));
        rustUiView.setString(76, getString(ShizukuHelper.isActive(this)
                ? R.string.shizuku_btn_disconnect
                : R.string.shizuku_btn_connect));
        rustUiView.setString(79, featureHelper.getFacecamSummaryText());
        updateLiveTimerString();

        rustUiView.syncState(stateInts);
    }

    private String buildLiveSpecText() {
        String[] codecs = {"H.264", "H.265", "AV1", getString(R.string.codec_av1_sw)};
        String dynLabel = getString(R.string.option_dyn);
        int cIdx = Math.max(0, Math.min(3, settings.getCodec()));
        int[] dims = settings.getCaptureMode() == SettingsManager.CAPTURE_MODE_CUSTOM_AREA
                ? settings.getCropAreaDimensions(16, 16)
                : settings.getResolutionDimensions(settings.getResolution(), 2, 2);
        dims = settings.fitToSelectedCodec(dims);
        String fpsStr = settings.isDynamicFps()
                ? (dynLabel + "(" + settings.getDynamicMaxFps() + ")")
                : String.valueOf(settings.getFpsValue());
        String brStr = settings.isDynamicBitrate()
                ? dynLabel
                : ((settings.getBitrateValue() / 1_000_000) + "M");
        String modeStr = settings.getBitrateMode() == 1 ? "CBR" : "VBR";
        // Isolate translated parts so Arabic text cannot reorder the numbers
        return String.format(Locale.US, "\u2068%s\u2069 • %d×%d • \u2068%s\u2069 FPS • \u2068%s\u2069 %s",
                codecs[cIdx], dims[0], dims[1], fpsStr, brStr, modeStr);
    }

    private void handleUiAction(int actionId, int arg) {
        switch (actionId) {
            case RustUiBridge.ACT_SET_CODEC:
                settings.setCodec(arg);
                if (arg == 3) {
                    showAv1SoftwareDialog();
                }
                break;
            case RustUiBridge.ACT_SET_ORIENTATION:
                settings.setOrientation(arg);
                break;
            case RustUiBridge.ACT_SET_RESOLUTION:
                settings.setResolution(arg);
                break;
            case RustUiBridge.ACT_SET_FPS:
                settings.setFps(arg);
                break;
            case RustUiBridge.ACT_SET_BITRATE:
                settings.setBitrate(arg);
                break;
            case RustUiBridge.ACT_SET_BITRATE_MODE:
                settings.setBitrateMode(arg);
                break;
            case RustUiBridge.ACT_SET_AUDIO_SOURCE:
                settings.setAudioSource(arg);
                break;
            case RustUiBridge.ACT_SET_AUDIO_QUALITY:
                settings.setAudioQuality(arg);
                break;
            case RustUiBridge.ACT_SET_AUDIO_MIX_BALANCE:
                settings.setAudioMixBalance(arg);
                RecorderService.syncAudioMixBalance(arg);
                break;
            case RustUiBridge.ACT_SET_HDR_ENABLED:
                settings.setHdrEnabled(arg != 0);
                break;
            case RustUiBridge.ACT_SET_COUNTDOWN:
                settings.setCountdownMode(arg);
                break;
            case RustUiBridge.ACT_SET_STOP_SCREEN_OFF:
                settings.setStopOnScreenOff(arg != 0);
                break;
            case RustUiBridge.ACT_SET_FLOATING_BUBBLE:
                handleFloatingBubbleToggle(arg != 0);
                break;
            case RustUiBridge.ACT_SET_BUBBLE_GEAR:
                settings.setBubbleGearEnabled(arg != 0);
                RecorderService.syncFloatingBubble(this);
                break;
            case RustUiBridge.ACT_SET_BUBBLE_REC_MODE:
                settings.setBubbleRecordingMode(arg);
                break;
            case RustUiBridge.ACT_SET_SHOW_TOUCHES:
                handleShowTouchesToggle(arg != 0);
                break;
            case RustUiBridge.ACT_SET_STATS_OVERLAY:
                handleStatsOverlayToggle(arg != 0);
                break;
            case RustUiBridge.ACT_SET_CAPTURE_MODE:
                if (arg == SettingsManager.CAPTURE_MODE_SINGLE_APP
                        && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    Toast.makeText(this, R.string.toast_single_app_android14, Toast.LENGTH_SHORT).show();
                }
                settings.setCaptureMode(arg);
                ShizukuHelper.syncProjectMediaAsync(this);
                break;
            case RustUiBridge.ACT_SET_THEME:
                GlassStyleHelper.setUiTheme(this, arg);
                RecorderService.refreshFloatingTheme();
                StatsOverlayController.refreshActiveTheme(this);
                break;
            case RustUiBridge.ACT_SET_ACCENT:
                GlassStyleHelper.setActiveAccentIndex(this, arg);
                RecorderService.refreshFloatingTheme();
                StatsOverlayController.refreshActiveTheme(this);
                break;
            case RustUiBridge.ACT_TAP_RECORD_STOP:
                handleRecordOrStopTap();
                return;
            case RustUiBridge.ACT_TAP_SELECT_AREA:
                featureHelper.openCropAreaSelector(this::syncRustUi);
                return;
            case RustUiBridge.ACT_TAP_SHIZUKU:
                featureHelper.handleShizukuAction();
                break;
            case RustUiBridge.ACT_TAP_FACECAM:
                featureHelper.showFacecamCustomizeDialog(this::syncRustUi);
                return;
            case RustUiBridge.ACT_TAP_CHANGE_SAVE:
                launchSaveFolderPicker();
                return;
            case RustUiBridge.ACT_TAP_RESET_SAVE:
                settings.clearCustomSaveLocation();
                Toast.makeText(this, R.string.toast_save_location_reset, Toast.LENGTH_SHORT).show();
                break;
            case RustUiBridge.ACT_TAP_EDIT_NAMING:
                showNamingTemplateDialog();
                return;
            case RustUiBridge.ACT_TAP_OPEN_RECORDINGS:
                showRecordingsBrowserDialog();
                return;
            case RustUiBridge.ACT_TAP_LANGUAGE:
                showLanguagePickerDialog();
                return;
            case RustUiBridge.ACT_TAP_GUIDE:
                showGuideDialog();
                return;
            case RustUiBridge.ACT_TAP_ABOUT_GITHUB:
                openExternalUrl(URL_GITHUB);
                return;
            case RustUiBridge.ACT_TAP_ABOUT_KOFI:
                openExternalUrl(URL_KOFI);
                return;
            case RustUiBridge.ACT_TAP_UPDATE:
                updateBanner.openStore();
                return;
            case RustUiBridge.ACT_DISMISS_UPDATE:
                updateBanner.hide();
                return;
            default:
                break;
        }
        ControlCenterWidgetProvider.updateAllWidgets(this);
        syncRustUi();
    }

    private void handleFloatingBubbleToggle(boolean enabled) {
        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            settings.setFloatingControlEnabled(false);
            showOverlayPermissionDialog();
            return;
        }
        settings.setFloatingControlEnabled(enabled);
        RecorderService.syncFloatingBubble(this);
    }

    private void handleShowTouchesToggle(boolean enabled) {
        if (enabled && !ShowTouchesHelper.canControl(this)) {
            if (ShizukuHelper.isAvailable() && !ShizukuHelper.hasPermission()) {
                ShizukuHelper.requestPermission(this);
            }
            settings.setShowTouchesEnabled(false);
            Toast.makeText(this, R.string.toast_show_touches_needs_permission, Toast.LENGTH_LONG).show();
            return;
        }
        settings.setShowTouchesEnabled(enabled);
    }

    private void handleStatsOverlayToggle(boolean enabled) {
        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            settings.setStatsOverlayEnabled(false);
            Toast.makeText(this, R.string.toast_stats_overlay_permission, Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        settings.setStatsOverlayEnabled(enabled);
        if (RecorderService.isRecording()) {
            if (enabled) {
                StatsOverlayController.getInstance(this).show();
            } else {
                StatsOverlayController.getInstance(this).dismiss();
            }
        }
    }

    private void handleRecordOrStopTap() {
        if (RecorderService.isRecording()) {
            Intent stopIntent = new Intent(this, RecorderService.class);
            stopIntent.setAction(RecorderService.ACTION_STOP);
            startService(stopIntent);
            return;
        }
        if (!checkAndRequestRuntimePermissions()) {
            return;
        }
        launchScreenCaptureConsent();
    }

    private boolean checkAndRequestRuntimePermissions() {
        List<String> needed = new ArrayList<>();
        if (settings.getAudioSource() != 0
                && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), PERMISSION_REQUEST_CODE);
            return false;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private void launchScreenCaptureConsent() {
        if (projectionManager == null) return;
        try {
            ShizukuHelper.syncProjectMediaNow(this);
            startActivityForResult(settings.createCaptureIntent(projectionManager), SCREEN_CAPTURE_REQUEST_CODE);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch screen capture consent", e);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE && grantResults.length > 0) {
            launchScreenCaptureConsent();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == SCREEN_CAPTURE_REQUEST_CODE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                RecorderService.setProjectionData(resultCode, data);
                Intent serviceIntent = new Intent(this, RecorderService.class);
                serviceIntent.setAction(RecorderService.ACTION_START);
                serviceIntent.putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode);
                serviceIntent.putExtra(RecorderService.EXTRA_DATA, data);
                ContextCompat.startForegroundService(this, serviceIntent);
            }
        } else if (requestCode == SAF_TREE_REQUEST_CODE && resultCode == Activity.RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    int flags = data.getFlags()
                            & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    if ((flags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
                        flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                    }
                    getContentResolver().takePersistableUriPermission(treeUri, flags);
                    if (!RecordingStorageHelper.hasPersistedTreePermission(this, treeUri)) {
                        Toast.makeText(this, R.string.toast_save_location_invalid, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Uri oldUri = settings.getCustomSaveTreeUri();
                    String displayPath = RecordingStorageHelper.formatTreeDisplayPath(treeUri);
                    settings.setCustomSaveLocation(treeUri, displayPath);
                    if (oldUri != null && !oldUri.equals(treeUri)) {
                        try {
                            getContentResolver().releasePersistableUriPermission(
                                    oldUri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        } catch (Exception ignored) {}
                    }
                    Toast.makeText(this, getString(R.string.saved_in_path_format, displayPath), Toast.LENGTH_SHORT).show();
                    syncRustUi();
                } catch (Exception e) {
                    Log.e(TAG, "Failed persisting SAF tree permission", e);
                    Toast.makeText(this, R.string.toast_save_location_invalid, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void launchSaveFolderPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Uri currentTree = settings.getCustomSaveTreeUri();
                if (currentTree != null) {
                    intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, currentTree);
                }
            }
            startActivityForResult(intent, SAF_TREE_REQUEST_CODE);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_save_location_fallback, Toast.LENGTH_SHORT).show();
        }
    }

    private Dialog createThemedDialog(String title, LinearLayout outCard) {
        int accent = GlassStyleHelper.getActiveAccentColor(this);
        int pad = GlassStyleHelper.dpToPx(this, 18f);
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        outCard.setOrientation(LinearLayout.VERTICAL);
        outCard.setPadding(pad, pad, pad, pad);
        outCard.setBackground(GlassStyleHelper.createThemedOverlayDrawable(this, 20f, accent));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title.toUpperCase(Locale.ROOT));
        tvTitle.setTextColor(accent);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvTitle.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = GlassStyleHelper.dpToPx(this, 12f);
        outCard.addView(tvTitle, tlp);

        dlg.setContentView(outCard);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setDimAmount(0.68f);
            if (GlassStyleHelper.isFrostFlavor(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams attrs = win.getAttributes();
                attrs.setBlurBehindRadius(GlassStyleHelper.dpToPx(this, 16f));
                win.setAttributes(attrs);
            }
            int maxW = Math.min(
                    Math.round(getResources().getDisplayMetrics().widthPixels * 0.90f),
                    GlassStyleHelper.dpToPx(this, 420f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
    }

    private GradientDrawable createDialogInnerSurface(int accent, boolean highlighted) {
        int uiTheme = GlassStyleHelper.getUiTheme(this);
        int fill;
        if (highlighted) {
            fill = GlassStyleHelper.withAlpha(accent, 42);
        } else if (uiTheme == GlassStyleHelper.UI_THEME_FROST) {
            fill = Color.argb(38, 255, 255, 255);
        } else if (uiTheme == GlassStyleHelper.UI_THEME_SLATE) {
            fill = GlassStyleHelper.blendColors(0xFF1D2736, accent, 0.12f);
        } else {
            fill = 0xFF0A0D12;
        }
        int stroke = highlighted ? accent : Color.argb(56, 255, 255, 255);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(GlassStyleHelper.dpToPx(this, 12f));
        bg.setStroke(Math.max(1, GlassStyleHelper.dpToPx(this, highlighted ? 1.4f : 1f)), stroke);
        return bg;
    }

    private int contrastTextOn(int bgColor) {
        double lum = (0.299 * Color.red(bgColor) + 0.587 * Color.green(bgColor) + 0.114 * Color.blue(bgColor)) / 255.0;
        return lum > 0.52 ? 0xFF06090F : Color.WHITE;
    }

    private TextView createDialogActionButton(String label, int accent, boolean primary, View.OnClickListener onClick) {
        TextView btn = new TextView(this);
        btn.setText(label.toUpperCase(Locale.ROOT));
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        int hPad = GlassStyleHelper.dpToPx(this, 16f);
        int vPad = GlassStyleHelper.dpToPx(this, 11f);
        btn.setPadding(hPad, vPad, hPad, vPad);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(GlassStyleHelper.dpToPx(this, 12f));
        if (primary) {
            bg.setColor(accent);
            btn.setTextColor(contrastTextOn(accent));
        } else {
            bg.setColor(GlassStyleHelper.withAlpha(accent, 22));
            bg.setStroke(Math.max(1, GlassStyleHelper.dpToPx(this, 1.1f)), GlassStyleHelper.withAlpha(accent, 150));
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private void showRecordingsBrowserDialog() {
        List<RecordingStorageHelper.RecordingEntry> items =
                RecordingStorageHelper.listRecentRecordings(this, settings, 15);
        if (items.isEmpty()) {
            Toast.makeText(this, R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
            return;
        }
        int pad = GlassStyleHelper.dpToPx(this, 12f);
        int accent = GlassStyleHelper.getActiveAccentColor(this);

        LinearLayout card = new LinearLayout(this);
        Dialog dlg = createThemedDialog(getString(R.string.recordings_browser_title), card);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, GlassStyleHelper.dpToPx(this, 360f));
        card.addView(scroll, scrollLp);

        Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            List<RecordingStorageHelper.RecordingEntry> current =
                    RecordingStorageHelper.listRecentRecordings(this, settings, 15);
            list.removeAllViews();
            if (current.isEmpty()) {
                dlg.dismiss();
                Toast.makeText(this, R.string.toast_no_recordings, Toast.LENGTH_SHORT).show();
                return;
            }
            for (RecordingStorageHelper.RecordingEntry entry : current) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(pad, pad, pad, pad);
                row.setBackground(createDialogInnerSurface(accent, false));
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rowLp.bottomMargin = GlassStyleHelper.dpToPx(this, 10f);

                TextView title = new TextView(this);
                title.setText(entry.displayName);
                title.setTextColor(Color.WHITE);
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                title.setTypeface(null, Typeface.BOLD);
                row.addView(title);

                TextView meta = new TextView(this);
                meta.setText(formatRecordingMeta(entry));
                meta.setTextColor(0xFFB4C0D0);
                meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                meta.setPadding(0, GlassStyleHelper.dpToPx(this, 2f), 0, GlassStyleHelper.dpToPx(this, 8f));
                row.addView(meta);

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);

                actions.addView(createClipActionChip(getString(R.string.btn_play), accent, v -> {
                    dlg.dismiss();
                    openVideoUri(entry.uri);
                }));
                actions.addView(createClipActionChip(getString(R.string.btn_share), accent, v -> {
                    shareVideoUri(entry.uri);
                }));
                actions.addView(createClipActionChip(getString(R.string.notification_action_delete), 0xFFEF4444, v -> {
                    RecordingStorageHelper.deleteOutput(this, entry.uri, null);
                    rebuildRef[0].run();
                }));

                row.addView(actions);
                list.addView(row, rowLp);
            }
        };
        rebuildRef[0].run();

        TextView btnDone = createDialogActionButton(getString(R.string.btn_done), accent, true, v -> dlg.dismiss());
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        doneLp.topMargin = GlassStyleHelper.dpToPx(this, 12f);
        card.addView(btnDone, doneLp);
        trackAndShowDialog(dlg);
    }

    private TextView createClipActionChip(String label, int color, View.OnClickListener onClick) {
        TextView btn = new TextView(this);
        btn.setText(label.toUpperCase(Locale.ROOT));
        btn.setTextColor(color);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btn.setTypeface(null, Typeface.BOLD);
        int hPad = GlassStyleHelper.dpToPx(this, 12f);
        int vPad = GlassStyleHelper.dpToPx(this, 6f);
        btn.setPadding(hPad, vPad, hPad, vPad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(GlassStyleHelper.withAlpha(color, 26));
        bg.setCornerRadius(GlassStyleHelper.dpToPx(this, 9f));
        bg.setStroke(Math.max(1, GlassStyleHelper.dpToPx(this, 1f)), GlassStyleHelper.withAlpha(color, 175));
        btn.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(GlassStyleHelper.dpToPx(this, 8f));
        btn.setLayoutParams(lp);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private String formatRecordingMeta(RecordingStorageHelper.RecordingEntry entry) {
        double mb = entry.sizeBytes / (1024.0 * 1024.0);
        String sizeStr = mb >= 1.0
                ? String.format(Locale.US, "%.1f MB", mb)
                : String.format(Locale.US, "%d KB", Math.max(1L, entry.sizeBytes / 1024L));
        if (entry.durationMs > 0L) {
            long totalSec = entry.durationMs / 1000L;
            return String.format(Locale.US, "%02d:%02d • %s", totalSec / 60L, totalSec % 60L, sizeStr);
        }
        return sizeStr;
    }

    private void openVideoUri(Uri uri) {
        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW);
            viewIntent.setDataAndType(uri, "video/mp4");
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(viewIntent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_video_player, Toast.LENGTH_SHORT).show();
        }
    }

    private void shareVideoUri(Uri uri) {
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("video/mp4");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(share, getString(R.string.btn_share)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_video_player, Toast.LENGTH_SHORT).show();
        }
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.toast_no_browser, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (rustUiView != null && rustUiView.dismissModalIfOpen()) {
            return;
        }
        super.onBackPressed();
    }

    private void openOverlaySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ignored) {}
    }

    private void showThemedMessageDialog(
            int titleRes,
            int messageRes,
            int positiveRes,
            @Nullable Runnable onPositive,
            int negativeRes) {
        int accent = GlassStyleHelper.getActiveAccentColor(this);
        LinearLayout card = new LinearLayout(this);
        Dialog dlg = createThemedDialog(getString(titleRes), card);

        ScrollView scroll = new ScrollView(this);
        TextView body = new TextView(this);
        body.setText(messageRes);
        body.setTextColor(0xFFE2E8F0);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        body.setLineSpacing(GlassStyleHelper.dpToPx(this, 3f), 1.0f);
        scroll.addView(body);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = GlassStyleHelper.dpToPx(this, 16f);
        card.addView(scroll, slp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        if (negativeRes != 0) {
            TextView neg = createDialogActionButton(getString(negativeRes), accent, false, v -> dlg.dismiss());
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nlp.setMarginEnd(GlassStyleHelper.dpToPx(this, 8f));
            btnRow.addView(neg, nlp);
        }
        TextView pos = createDialogActionButton(getString(positiveRes), accent, true, v -> {
            dlg.dismiss();
            if (onPositive != null) onPositive.run();
        });
        btnRow.addView(pos, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow);
        trackAndShowDialog(dlg);
    }

    private void showOverlayPermissionDialog() {
        showThemedMessageDialog(
                R.string.dialog_overlay_permission_title,
                R.string.dialog_overlay_permission_message,
                R.string.btn_grant,
                this::openOverlaySettings,
                R.string.btn_cancel);
    }

    private void showAv1SoftwareDialog() {
        showThemedMessageDialog(
                R.string.dialog_av1_software_title,
                R.string.dialog_av1_software_message,
                R.string.dialog_av1_software_button,
                null,
                0);
    }

    private void showGuideDialog() {
        showThemedMessageDialog(
                R.string.guide_title,
                R.string.guide_message,
                R.string.guide_understood,
                null,
                0);
    }

    // Show the placeholder translated, but always store the fixed English token
    private String localizeNamingToken(String template) {
        return template.replace(SettingsManager.TIMESTAMP_TOKEN, getLocalizedNamingToken());
    }

    private String canonicalizeNamingToken(String template) {
        return template.replace(getLocalizedNamingToken(), SettingsManager.TIMESTAMP_TOKEN);
    }

    private String getLocalizedNamingToken() {
        return "{" + getString(R.string.naming_token_timestamp) + "}";
    }

    private void showNamingTemplateDialog() {
        int accent = GlassStyleHelper.getActiveAccentColor(this);
        int pad = GlassStyleHelper.dpToPx(this, 12f);
        LinearLayout card = new LinearLayout(this);
        Dialog dlg = createThemedDialog(getString(R.string.naming_template_label), card);

        TextView helper = new TextView(this);
        helper.setText(localizeNamingToken(getString(R.string.naming_template_helper)));
        helper.setTextColor(0xFFB4C0D0);
        helper.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        helper.setPadding(0, 0, 0, GlassStyleHelper.dpToPx(this, 10f));
        card.addView(helper);

        EditText input = new EditText(this);
        input.setText(localizeNamingToken(settings.getRawNamingTemplate()));
        input.setHint(localizeNamingToken("RecorderX_" + SettingsManager.TIMESTAMP_TOKEN));
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xFF7B8798);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        input.setSingleLine(true);
        input.setPadding(pad, pad, pad, pad);
        input.setBackground(createDialogInnerSurface(accent, true));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.bottomMargin = GlassStyleHelper.dpToPx(this, 14f);
        card.addView(input, ilp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnCancel = createDialogActionButton(getString(R.string.btn_cancel), accent, false, v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMarginEnd(GlassStyleHelper.dpToPx(this, 8f));
        btnRow.addView(btnCancel, clp);

        TextView btnSave = createDialogActionButton(getString(R.string.btn_done), accent, true, v -> {
            settings.setNamingTemplate(canonicalizeNamingToken(input.getText().toString().trim()));
            syncRustUi();
            dlg.dismiss();
        });
        btnRow.addView(btnSave, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow);
        trackAndShowDialog(dlg);
    }

    private void showLanguagePickerDialog() {
        List<LocaleManager.LanguageItem> all = LocaleManager.getSupportedLanguages();
        String currentCode = getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                .getString(LocaleManager.PREF_SELECTED_LANG, "sys");
        int accent = GlassStyleHelper.getActiveAccentColor(this);
        int pad = GlassStyleHelper.dpToPx(this, 12f);

        LinearLayout card = new LinearLayout(this);
        Dialog dlg = createThemedDialog(getString(R.string.dialog_language_title), card);

        EditText search = new EditText(this);
        search.setHint(R.string.search_language_hint);
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(0xFF7B8798);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        search.setSingleLine(true);
        search.setPadding(pad, pad, pad, pad);
        search.setBackground(createDialogInnerSurface(accent, false));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = GlassStyleHelper.dpToPx(this, 10f);
        card.addView(search, slp);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, GlassStyleHelper.dpToPx(this, 340f));
        card.addView(scroll, scrollLp);

        Runnable rebuildList = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            for (LocaleManager.LanguageItem item : all) {
                String label = "sys".equals(item.code)
                        ? getString(R.string.lang_system_default)
                        : item.getDisplayName();
                if (!q.isEmpty()
                        && !label.toLowerCase(Locale.ROOT).contains(q)
                        && !item.englishName.toLowerCase(Locale.ROOT).contains(q)
                        && !item.code.toLowerCase(Locale.ROOT).contains(q)) {
                    continue;
                }
                TextView row = new TextView(this);
                boolean active = item.code.equals(currentCode);
                row.setText(active ? ("✓  " + label) : label);
                row.setTextColor(active ? accent : 0xFFE2E8F0);
                row.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                row.setPadding(pad, GlassStyleHelper.dpToPx(this, 10f), pad, GlassStyleHelper.dpToPx(this, 10f));
                row.setBackground(createDialogInnerSurface(accent, active));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = GlassStyleHelper.dpToPx(this, 6f);
                row.setOnClickListener(v -> {
                    getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putString(LocaleManager.PREF_SELECTED_LANG, item.code)
                            .apply();
                    ControlCenterWidgetProvider.updateAllWidgets(this);
                    QuickRecordWidgetProvider.updateAllWidgets(this);
                    dlg.dismiss();
                    recreate();
                });
                list.addView(row, rlp);
            }
        };
        rebuildList.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { rebuildList.run(); }
            @Override public void afterTextChanged(Editable s) {}
        });

        TextView btnCancel = createDialogActionButton(getString(R.string.btn_cancel), accent, false, v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = GlassStyleHelper.dpToPx(this, 10f);
        card.addView(btnCancel, clp);
        trackAndShowDialog(dlg);
    }

    private void trackAndShowDialog(Dialog dlg) {
        if (isFinishing() || isDestroyed()) return;
        openDialogs.add(dlg);
        dlg.setOnDismissListener(d -> openDialogs.remove(d));
        dlg.show();
    }

    private void dismissAllDialogs() {
        List<Dialog> copy = new ArrayList<>(openDialogs);
        openDialogs.clear();
        for (Dialog d : copy) {
            try { if (d.isShowing()) d.dismiss(); } catch (Exception ignored) {}
        }
    }
}
