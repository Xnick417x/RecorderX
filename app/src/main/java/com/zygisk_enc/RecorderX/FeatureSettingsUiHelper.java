package com.zygisk_enc.RecorderX;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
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
        applyAccentColor(color, false);
    }

    public void applyAccentColor(int color, boolean isFrost) {
        boolean isDark = GlassStyleHelper.isDarkTheme(activity);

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
        if (ShizukuHelper.isActive(activity)) {
            ShizukuHelper.disconnect(activity);
            Toast.makeText(activity, R.string.toast_shizuku_disconnected, Toast.LENGTH_SHORT).show();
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
            btnShizuku.setText(ShizukuHelper.isActive(activity)
                    ? R.string.shizuku_btn_disconnect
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
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CameraOverlayController cam = CameraOverlayController.getInstance(activity);
        int accent = GlassStyleHelper.getActiveAccentColor(activity);
        boolean isFrost = GlassStyleHelper.isFrostFlavor(activity);
        boolean isDark = GlassStyleHelper.isDarkTheme(activity);
        float d = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(22 * d);
        int textPrimary = activity.getResources().getColor(R.color.text_primary, activity.getTheme());
        int trackInactive = activity.getResources().getColor(R.color.slider_track_inactive, activity.getTheme());

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        if (isFrost) {
            card.setBackground(GlassStyleHelper.createGlassDrawable(activity, 24f, accent, true));
        } else {
            GradientDrawable amoledBg = new GradientDrawable();
            amoledBg.setColor(activity.getResources().getColor(R.color.bg_main, activity.getTheme()));
            amoledBg.setCornerRadius(12 * d);
            amoledBg.setStroke(Math.max(1, Math.round(2 * d)), accent);
            card.setBackground(amoledBg);
        }

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(activity.getString(R.string.facecam_dialog_title).toUpperCase());
        tvTitle.setTextColor(accent);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tvTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        tvTitle.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = Math.round(10 * d);
        card.addView(tvTitle, titleLp);

        // Lens selector row
        card.addView(makeDialogLabel(activity.getString(R.string.facecam_lens_label), accent));
        LinearLayout lensRow = new LinearLayout(activity);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] lensBtns = new TextView[2];
        String[] lensNames = {
            activity.getString(R.string.camera_front),
            activity.getString(R.string.camera_back)
        };
        for (int i = 0; i < 2; i++) {
            final boolean front = (i == 0);
            lensBtns[i] = makeChipButton(lensNames[i], cam.isFrontCamera() == front, accent, isFrost);
            lensBtns[i].setOnClickListener(v -> {
                cam.setFrontCamera(front);
                styleChipButton(lensBtns[0], front, accent, isFrost);
                styleChipButton(lensBtns[1], !front, accent, isFrost);
                updateFacecamSummary();
            });
            lensRow.addView(lensBtns[i]);
        }
        card.addView(lensRow);

        // Shape selector row
        card.addView(makeDialogLabel(activity.getString(R.string.facecam_shape_label), accent));
        LinearLayout shapeRow = new LinearLayout(activity);
        shapeRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] shapeBtns = new TextView[5];
        for (int i = 0; i < 5; i++) {
            final int shape = i;
            shapeBtns[i] = makeChipButton(shapeLabel(shape), cam.getCurrentShape() == shape, accent, isFrost);
            shapeBtns[i].setOnClickListener(v -> {
                cam.setShape(shape);
                for (int j = 0; j < 5; j++) {
                    styleChipButton(shapeBtns[j], j == shape, accent, isFrost);
                }
                updateFacecamSummary();
            });
            shapeRow.addView(shapeBtns[i]);
        }
        card.addView(shapeRow);

        // Size slider (80..240 dp)
        TextView tvSize = makeDialogLabel(
                activity.getString(R.string.facecam_size_label, cam.getCurrentSizeDp()), accent);
        card.addView(tvSize);
        Slider slSize = makeDialogSlider(80f, 240f, 5f, cam.getCurrentSizeDp(), accent, textPrimary, trackInactive, isFrost, isDark);
        slSize.addOnChangeListener((slider, value, fromUser) -> {
            int dpVal = Math.round(value);
            tvSize.setText(activity.getString(R.string.facecam_size_label, dpVal));
            if (fromUser) {
                cam.setSize(dpVal);
                updateFacecamSummary();
            }
        });
        card.addView(slSize);

        // Opacity slider (30..100%)
        TextView tvOpacity = makeDialogLabel(
                activity.getString(R.string.facecam_opacity_label, cam.getOpacityPercent()), accent);
        card.addView(tvOpacity);
        Slider slOpacity = makeDialogSlider(30f, 100f, 5f, cam.getOpacityPercent(), accent, textPrimary, trackInactive, isFrost, isDark);
        slOpacity.addOnChangeListener((slider, value, fromUser) -> {
            int pct = Math.round(value);
            tvOpacity.setText(activity.getString(R.string.facecam_opacity_label, pct));
            if (fromUser) {
                cam.setOpacityPercent(pct);
                updateFacecamSummary();
            }
        });
        card.addView(slOpacity);

        SwitchMaterial swBorder = makeDialogSwitch(
                activity.getString(R.string.facecam_border_label), cam.isBorderEnabled(), accent, textPrimary);
        swBorder.setOnCheckedChangeListener((b, checked) -> cam.setBorderEnabled(checked));
        card.addView(swBorder);

        SwitchMaterial swLock = makeDialogSwitch(
                activity.getString(R.string.facecam_lock_label), cam.isPositionLocked(), accent, textPrimary);
        swLock.setOnCheckedChangeListener((b, checked) -> cam.setPositionLocked(checked));
        card.addView(swLock);

        MaterialButton btnDone = new MaterialButton(activity);
        btnDone.setText(R.string.btn_done);
        btnDone.setTextColor(Color.BLACK);
        btnDone.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btnDone.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        btnDone.setLetterSpacing(0.05f);
        btnDone.setBackgroundTintList(ColorStateList.valueOf(accent));
        btnDone.setCornerRadius(Math.round((isFrost ? 16 : 4) * d));
        btnDone.setElevation(0f);
        btnDone.setStateListAnimator(null);
        btnDone.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(48 * d));
        doneLp.topMargin = Math.round(14 * d);
        card.addView(btnDone, doneLp);

        FrameLayout container = new FrameLayout(activity);
        int outerMargin = Math.round(20 * d);
        container.setPadding(outerMargin, outerMargin, outerMargin, outerMargin);
        container.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(container);

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            if (isFrost) {
                dialog.getWindow().setDimAmount(0.45f);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                WindowManager.LayoutParams attrs = dialog.getWindow().getAttributes();
                attrs.setBlurBehindRadius(Math.round((isFrost ? 18 : 16) * d));
                dialog.getWindow().setAttributes(attrs);
            }
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(dialog.getWindow().getAttributes());
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            dialog.getWindow().setAttributes(lp);
        }

        View rootView = activity.findViewById(android.R.id.content);
        if (rootView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rootView.setRenderEffect(RenderEffect.createBlurEffect(15f, 15f, Shader.TileMode.CLAMP));
        }
        dialog.setOnDismissListener(dlg -> {
            if (rootView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                rootView.setRenderEffect(null);
            }
        });
        dialog.show();
    }

    private Slider makeDialogSlider(
            float from,
            float to,
            float step,
            float current,
            int accent,
            int textPrimary,
            int trackInactive,
            boolean isFrost,
            boolean isDark) {
        float d = activity.getResources().getDisplayMetrics().density;
        Slider slider = new Slider(activity);
        slider.setValueFrom(from);
        slider.setValueTo(to);
        slider.setStepSize(step);
        float snapped = from + Math.round((current - from) / step) * step;
        slider.setValue(Math.max(from, Math.min(to, snapped)));
        slider.setTrackHeight(Math.round((isFrost ? 14 : 18) * d));
        slider.setThumbRadius(Math.round(9 * d));
        slider.setThumbTintList(ColorStateList.valueOf(textPrimary));
        if (isFrost) {
            GlassStyleHelper.applySliderGlassAccent(slider, accent, isDark);
        } else {
            slider.setTrackActiveTintList(ColorStateList.valueOf(accent));
            slider.setTrackInactiveTintList(ColorStateList.valueOf(trackInactive));
            slider.setHaloTintList(ColorStateList.valueOf(GlassStyleHelper.withAlpha(accent, 48)));
            slider.setTickVisible(false);
            slider.setLabelBehavior(com.google.android.material.slider.LabelFormatter.LABEL_GONE);
        }
        return slider;
    }

    private SwitchMaterial makeDialogSwitch(String label, boolean checked, int accent, int textPrimary) {
        float d = activity.getResources().getDisplayMetrics().density;
        SwitchMaterial sw = new SwitchMaterial(activity);
        sw.setText(label);
        sw.setTextColor(textPrimary);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sw.setTypeface(Typeface.DEFAULT_BOLD);
        sw.setChecked(checked);
        sw.setThumbTintList(ColorStateList.valueOf(textPrimary));
        sw.setTrackTintList(ColorStateList.valueOf(accent));
        sw.setPadding(0, Math.round(4 * d), 0, Math.round(4 * d));
        return sw;
    }

    private TextView makeDialogLabel(String text, int accent) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(accent);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, Math.round(12 * d), 0, Math.round(6 * d));
        return tv;
    }

    private TextView makeChipButton(String text, boolean selected, int accent, boolean isFrost) {
        float d = activity.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(activity);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, Math.round(36 * d), 1f);
        lp.setMargins(Math.round(3 * d), 0, Math.round(3 * d), 0);
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        styleChipButton(tv, selected, accent, isFrost);
        return tv;
    }

    private void styleChipButton(TextView tv, boolean selected, int accent, boolean isFrost) {
        float d = activity.getResources().getDisplayMetrics().density;
        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius((isFrost ? 12 : 4) * d);
            bg.setColor(accent);
            tv.setBackground(bg);
            tv.setTextColor(Color.BLACK);
        } else if (isFrost) {
            tv.setBackground(GlassStyleHelper.createGlassPillDrawable(activity, 12f, accent));
            tv.setTextColor(activity.getResources().getColor(R.color.text_primary, activity.getTheme()));
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(4 * d);
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.max(1, Math.round(d)), accent);
            tv.setBackground(bg);
            tv.setTextColor(activity.getResources().getColor(R.color.text_primary, activity.getTheme()));
        }
    }
}
