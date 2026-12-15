package com.zygisk_enc.RecorderX;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;

public class FeatureSettingsUiHelper {
    private final Activity activity;
    private final SettingsManager settings;
    private ShizukuHelper.StatusListener shizukuListener;
    private boolean suppressCallbacks = false;

    public FeatureSettingsUiHelper(Activity activity, SettingsManager settings) {
        this.activity = activity;
        this.settings = settings;
    }

    public void init() {
        ShizukuHelper.init(activity);
        if (settings.isShizukuEnabled() && ShizukuHelper.hasPermission()) {
            ShizukuHelper.ensureBound(activity);
        }

        shizukuListener = this::updateShizukuUi;
        ShizukuHelper.addStatusListener(shizukuListener);

        View btnShizuku = activity.findViewById(R.id.btnShizukuAction);
        if (btnShizuku != null) {
            btnShizuku.setOnClickListener(v -> handleShizukuAction());
        }
        setupShowTouchesSwitch();
        setupBubbleRecModeSlider();
        setupStatsOverlaySwitch();
        setupCaptureModeUi();
        View btnFacecam = activity.findViewById(R.id.btnCustomizeFacecam);
        if (btnFacecam != null) {
            btnFacecam.setOnClickListener(v -> showFacecamCustomizeDialog());
        }
        updateFacecamSummary();
        updateShizukuUi();
    }

    public void onResume() {
        if (settings.isShizukuEnabled() && ShizukuHelper.hasPermission()) {
            ShizukuHelper.ensureBound(activity);
        }
        syncShowTouchesSwitch();
        syncBubbleRecModeSlider();
        syncStatsOverlaySwitch();
        syncCaptureModeUi();
        updateFacecamSummary();
        updateShizukuUi();
    }

    public void onDestroy() {
        if (shizukuListener != null) {
            ShizukuHelper.removeStatusListener(shizukuListener);
            shizukuListener = null;
        }
    }

    public void applyAccentColor(int color) {
        View cardExtras = activity.findViewById(R.id.cardExtrasSubsystem);
        boolean isFrost = cardExtras != null;
        boolean isDark = GlassStyleHelper.isDarkMode(activity);

        if (isFrost) {
            cardExtras.setBackground(GlassStyleHelper.createGlassCardDrawable(activity, 24f, color));
        }

        TextView headerExtras = activity.findViewById(R.id.headerExtrasSubsystem);
        if (headerExtras != null) {
            headerExtras.setTextColor(color);
        }

        View shizukuRow = activity.findViewById(R.id.shizukuRow);
        if (isFrost && shizukuRow != null) {
            shizukuRow.setBackground(GlassStyleHelper.createGlassPillDrawable(activity, 14f, color));
        }

        MaterialButton btnShizuku = activity.findViewById(R.id.btnShizukuAction);
        if (btnShizuku != null) {
            btnShizuku.setStrokeColor(ColorStateList.valueOf(color));
            if (isFrost) {
                btnShizuku.setBackgroundTintList(ColorStateList.valueOf(
                        GlassStyleHelper.withAlpha(color, isDark ? 28 : 18)));
            }
        }

        SwitchMaterial switchShowTouches = activity.findViewById(R.id.switchShowTouches);
        if (switchShowTouches != null) {
            switchShowTouches.setTrackTintList(ColorStateList.valueOf(color));
        }

        View facecamRow = activity.findViewById(R.id.facecamCustomizeRow);
        if (isFrost && facecamRow != null) {
            facecamRow.setBackground(GlassStyleHelper.createGlassPillDrawable(activity, 14f, color));
        }

        MaterialButton btnFacecam = activity.findViewById(R.id.btnCustomizeFacecam);
        if (btnFacecam != null) {
            btnFacecam.setStrokeColor(ColorStateList.valueOf(color));
            if (isFrost) {
                btnFacecam.setBackgroundTintList(ColorStateList.valueOf(
                        GlassStyleHelper.withAlpha(color, isDark ? 28 : 18)));
            }
        }

        Slider bubbleRecSlider = activity.findViewById(R.id.bubbleRecModeSlider);
        if (bubbleRecSlider != null) {
            bubbleRecSlider.setTrackActiveTintList(ColorStateList.valueOf(color));
            if (isFrost) {
                GlassStyleHelper.applySliderGlassAccent(bubbleRecSlider, color, isDark);
            }
        }

        SwitchMaterial switchStats = activity.findViewById(R.id.switchStatsOverlay);
        if (switchStats != null) {
            switchStats.setTrackTintList(ColorStateList.valueOf(color));
        }

        Slider captureModeSlider = activity.findViewById(R.id.captureModeSlider);
        if (captureModeSlider != null) {
            captureModeSlider.setTrackActiveTintList(ColorStateList.valueOf(color));
            if (isFrost) {
                GlassStyleHelper.applySliderGlassAccent(captureModeSlider, color, isDark);
            }
        }

        View cropAreaRow = activity.findViewById(R.id.cropAreaRow);
        if (isFrost && cropAreaRow != null) {
            cropAreaRow.setBackground(GlassStyleHelper.createGlassPillDrawable(activity, 14f, color));
        }

        MaterialButton btnSelectCrop = activity.findViewById(R.id.btnSelectCropArea);
        if (btnSelectCrop != null) {
            btnSelectCrop.setStrokeColor(ColorStateList.valueOf(color));
            if (isFrost) {
                btnSelectCrop.setBackgroundTintList(ColorStateList.valueOf(
                        GlassStyleHelper.withAlpha(color, isDark ? 28 : 18)));
            }
        }
    }

    private void setupCaptureModeUi() {
        Slider slider = activity.findViewById(R.id.captureModeSlider);
        if (slider != null) {
            String[] opts = activity.getResources().getStringArray(R.array.capture_mode_options);
            slider.setLabelFormatter(value -> {
                int idx = (int) value;
                return (idx >= 0 && idx < opts.length) ? opts[idx] : String.valueOf(idx);
            });
            slider.addOnChangeListener((s, value, fromUser) -> {
                if (!fromUser) return;
                int mode = (int) value;
                if (mode == SettingsManager.CAPTURE_MODE_SINGLE_APP
                        && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    Toast.makeText(activity, R.string.toast_single_app_android14, Toast.LENGTH_SHORT).show();
                }
                settings.setCaptureMode(mode);
                syncCaptureModeUi();
            });
        }
        View btnSelect = activity.findViewById(R.id.btnSelectCropArea);
        if (btnSelect != null) {
            btnSelect.setOnClickListener(v -> openCropAreaSelector());
        }
        syncCaptureModeUi();
    }

    private void syncCaptureModeUi() {
        int mode = settings.getCaptureMode();
        Slider slider = activity.findViewById(R.id.captureModeSlider);
        if (slider != null) {
            slider.setValue(mode);
        }
        View cropRow = activity.findViewById(R.id.cropAreaRow);
        if (cropRow != null) {
            cropRow.setVisibility(mode == SettingsManager.CAPTURE_MODE_CUSTOM_AREA ? View.VISIBLE : View.GONE);
        }
        TextView tvCrop = activity.findViewById(R.id.tvCropAreaSummary);
        if (tvCrop != null) {
            int[] dims = settings.getCropAreaDimensions(2, 2);
            tvCrop.setText(dims[0] + " × " + dims[1] + " px");
        }
    }

    private void openCropAreaSelector() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {
            Toast.makeText(activity, R.string.toast_crop_overlay_permission, Toast.LENGTH_SHORT).show();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
            } catch (Exception ignored) {}
            return;
        }
        CropAreaOverlayController.getInstance(activity).showSelector(() -> {
            syncCaptureModeUi();
            Toast.makeText(activity, R.string.toast_crop_area_saved, Toast.LENGTH_SHORT).show();
        });
    }

    private void setupStatsOverlaySwitch() {
        SwitchMaterial sw = activity.findViewById(R.id.switchStatsOverlay);
        if (sw == null) return;
        syncStatsOverlaySwitch();
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressCallbacks) return;
            if (isChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {
                Toast.makeText(activity, R.string.toast_stats_overlay_permission, Toast.LENGTH_SHORT).show();
                suppressCallbacks = true;
                sw.setChecked(false);
                suppressCallbacks = false;
                settings.setStatsOverlayEnabled(false);
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName()));
                    activity.startActivity(intent);
                } catch (Exception ignored) {}
                return;
            }
            settings.setStatsOverlayEnabled(isChecked);
            if (isChecked && RecorderService.isRecording()) {
                StatsOverlayController.getInstance(activity).show();
            } else if (!isChecked && StatsOverlayController.isOverlayShowing()) {
                StatsOverlayController.getInstance(activity).dismiss();
            }
        });
    }

    private void syncStatsOverlaySwitch() {
        SwitchMaterial sw = activity.findViewById(R.id.switchStatsOverlay);
        if (sw == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {
            settings.setStatsOverlayEnabled(false);
        }
        suppressCallbacks = true;
        sw.setChecked(settings.isStatsOverlayEnabled());
        suppressCallbacks = false;
    }

    private void setupBubbleRecModeSlider() {
        Slider slider = activity.findViewById(R.id.bubbleRecModeSlider);
        if (slider == null) return;
        String[] opts = activity.getResources().getStringArray(R.array.bubble_rec_mode_options);
        slider.setLabelFormatter(value -> {
            int idx = (int) value;
            return (idx >= 0 && idx < opts.length) ? opts[idx] : String.valueOf(idx);
        });
        syncBubbleRecModeSlider();
        slider.addOnChangeListener((s, value, fromUser) -> {
            if (fromUser) {
                settings.setBubbleRecordingMode((int) value);
            }
        });
    }

    private void syncBubbleRecModeSlider() {
        Slider slider = activity.findViewById(R.id.bubbleRecModeSlider);
        if (slider == null) return;
        slider.setValue(settings.getBubbleRecordingMode());
    }

    private void setupShowTouchesSwitch() {
        SwitchMaterial sw = activity.findViewById(R.id.switchShowTouches);
        if (sw == null) return;
        syncShowTouchesSwitch();
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressCallbacks) return;
            if (isChecked && !ShowTouchesHelper.canControl(activity)) {
                if (ShizukuHelper.isAvailable() && !ShizukuHelper.hasPermission()) {
                    ShizukuHelper.requestPermission(activity);
                }
                Toast.makeText(activity, R.string.toast_show_touches_needs_permission, Toast.LENGTH_SHORT).show();
                suppressCallbacks = true;
                sw.setChecked(false);
                suppressCallbacks = false;
                settings.setShowTouchesEnabled(false);
                return;
            }
            settings.setShowTouchesEnabled(isChecked);
            if (!isChecked) {
                ShowTouchesHelper.restoreAfterRecording(activity);
            }
        });
    }

    private void syncShowTouchesSwitch() {
        SwitchMaterial sw = activity.findViewById(R.id.switchShowTouches);
        if (sw == null) return;
        suppressCallbacks = true;
        sw.setChecked(settings.isShowTouchesEnabled());
        suppressCallbacks = false;
    }

    private void handleShizukuAction() {
        if (!ShizukuHelper.isAvailable()) {
            Toast.makeText(activity, R.string.toast_shizuku_not_running, Toast.LENGTH_SHORT).show();
            updateShizukuUi();
            return;
        }
        if (ShizukuHelper.hasPermission()) {
            settings.setShizukuEnabled(true);
            ShizukuHelper.ensureBound(activity);
            ShizukuHelper.grantElevatedPermissionsAsync(activity);
            Toast.makeText(activity, R.string.toast_shizuku_granted, Toast.LENGTH_SHORT).show();
            updateShizukuUi();
            return;
        }
        if (!ShizukuHelper.requestPermission(activity)) {
            Toast.makeText(activity, R.string.toast_shizuku_not_running, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateShizukuUi() {
        TextView tvStatus = activity.findViewById(R.id.tvShizukuStatus);
        if (tvStatus != null) {
            tvStatus.setText(ShizukuHelper.getStatusText(activity));
        }
        MaterialButton btnShizuku = activity.findViewById(R.id.btnShizukuAction);
        if (btnShizuku != null) {
            btnShizuku.setText(ShizukuHelper.hasPermission()
                    ? R.string.shizuku_btn_connected
                    : R.string.shizuku_btn_connect);
        }
    }

    private String shapeLabel(int shape) {
        switch (shape) {
            case CameraOverlayController.SHAPE_ROUNDED_RECT:
                return activity.getString(R.string.camera_shape_rect);
            case CameraOverlayController.SHAPE_SQUARE:
                return activity.getString(R.string.camera_shape_square);
            case CameraOverlayController.SHAPE_PORTRAIT:
                return activity.getString(R.string.camera_shape_portrait);
            case CameraOverlayController.SHAPE_LANDSCAPE:
                return activity.getString(R.string.camera_shape_landscape);
            default:
                return activity.getString(R.string.camera_shape_circle);
        }
    }

    private void updateFacecamSummary() {
        TextView tv = activity.findViewById(R.id.tvFacecamSummary);
        if (tv == null) return;
        CameraOverlayController cam = CameraOverlayController.getInstance(activity);
        String lens = cam.isFrontCamera()
                ? activity.getString(R.string.camera_front)
                : activity.getString(R.string.camera_back);
        tv.setText(lens + " • " + shapeLabel(cam.getCurrentShape())
                + " • " + cam.getCurrentSizeDp() + "dp • " + cam.getOpacityPercent() + "%");
    }

    private void showFacecamCustomizeDialog() {
        CameraOverlayController cam = CameraOverlayController.getInstance(activity);
        int accent = GlassStyleHelper.getActiveAccentColor(activity);
        float d = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(18 * d);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        // Lens selector row
        TextView tvLensTitle = makeDialogLabel(activity.getString(R.string.facecam_lens_label), accent);
        root.addView(tvLensTitle);
        LinearLayout lensRow = new LinearLayout(activity);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] lensBtns = new TextView[2];
        String[] lensNames = {
            activity.getString(R.string.camera_front),
            activity.getString(R.string.camera_back)
        };
        for (int i = 0; i < 2; i++) {
            final boolean front = (i == 0);
            lensBtns[i] = makeChipButton(lensNames[i], cam.isFrontCamera() == front, accent);
            lensBtns[i].setOnClickListener(v -> {
                cam.setFrontCamera(front);
                styleChipButton(lensBtns[0], front, accent);
                styleChipButton(lensBtns[1], !front, accent);
                updateFacecamSummary();
            });
            lensRow.addView(lensBtns[i]);
        }
        root.addView(lensRow);

        // Shape selector row
        TextView tvShapeTitle = makeDialogLabel(activity.getString(R.string.facecam_shape_label), accent);
        root.addView(tvShapeTitle);
        LinearLayout shapeRow = new LinearLayout(activity);
        shapeRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] shapeBtns = new TextView[5];
        for (int i = 0; i < 5; i++) {
            final int shape = i;
            shapeBtns[i] = makeChipButton(shapeLabel(shape), cam.getCurrentShape() == shape, accent);
            shapeBtns[i].setOnClickListener(v -> {
                cam.setShape(shape);
                for (int j = 0; j < 5; j++) {
                    styleChipButton(shapeBtns[j], j == shape, accent);
                }
                updateFacecamSummary();
            });
            shapeRow.addView(shapeBtns[i]);
        }
        root.addView(shapeRow);

        // Size seekbar (80..240 dp)
        TextView tvSize = makeDialogLabel(
                activity.getString(R.string.facecam_size_label, cam.getCurrentSizeDp()), accent);
        root.addView(tvSize);
        SeekBar sbSize = new SeekBar(activity);
        sbSize.setMax(160);
        sbSize.setProgress(Math.max(0, Math.min(160, cam.getCurrentSizeDp() - 80)));
        sbSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int dpVal = 80 + progress;
                tvSize.setText(activity.getString(R.string.facecam_size_label, dpVal));
                if (fromUser) {
                    cam.setSize(dpVal);
                    updateFacecamSummary();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbSize);

        // Opacity seekbar (30..100%)
        TextView tvOpacity = makeDialogLabel(
                activity.getString(R.string.facecam_opacity_label, cam.getOpacityPercent()), accent);
        root.addView(tvOpacity);
        SeekBar sbOpacity = new SeekBar(activity);
        sbOpacity.setMax(70);
        sbOpacity.setProgress(Math.max(0, Math.min(70, cam.getOpacityPercent() - 30)));
        sbOpacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = 30 + progress;
                tvOpacity.setText(activity.getString(R.string.facecam_opacity_label, pct));
                if (fromUser) {
                    cam.setOpacityPercent(pct);
                    updateFacecamSummary();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        root.addView(sbOpacity);

        SwitchMaterial swBorder = new SwitchMaterial(activity);
        swBorder.setText(R.string.facecam_border_label);
        swBorder.setChecked(cam.isBorderEnabled());
        swBorder.setTrackTintList(ColorStateList.valueOf(accent));
        swBorder.setOnCheckedChangeListener((b, checked) -> cam.setBorderEnabled(checked));
        root.addView(swBorder);

        SwitchMaterial swLock = new SwitchMaterial(activity);
        swLock.setText(R.string.facecam_lock_label);
        swLock.setChecked(cam.isPositionLocked());
        swLock.setTrackTintList(ColorStateList.valueOf(accent));
        swLock.setOnCheckedChangeListener((b, checked) -> cam.setPositionLocked(checked));
        root.addView(swLock);

        new AlertDialog.Builder(activity)
                .setTitle(R.string.facecam_dialog_title)
                .setView(root)
                .setPositiveButton(R.string.btn_done, null)
                .show();
    }

    private TextView makeDialogLabel(String text, int accent) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(accent);
        tv.setTextSize(12f);
        tv.setPadding(0, Math.round(10 * d), 0, Math.round(6 * d));
        return tv;
    }

    private TextView makeChipButton(String text, boolean selected, int accent) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, Math.round(34 * d), 1f);
        lp.setMargins(Math.round(3 * d), 0, Math.round(3 * d), 0);
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextSize(11f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        styleChipButton(tv, selected, accent);
        return tv;
    }

    private void styleChipButton(TextView tv, boolean selected, int accent) {
        float d = activity.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(8 * d);
        if (selected) {
            bg.setColor(accent);
            tv.setTextColor(Color.BLACK);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.max(1, Math.round(d)), accent);
            tv.setTextColor(activity.getResources().getColor(R.color.text_primary, activity.getTheme()));
        }
        tv.setBackground(bg);
    }
}
