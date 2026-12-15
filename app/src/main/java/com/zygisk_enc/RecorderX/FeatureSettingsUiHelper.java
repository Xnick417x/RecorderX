package com.zygisk_enc.RecorderX;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.button.MaterialButton;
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
        updateShizukuUi();
    }

    public void onResume() {
        if (settings.isShizukuEnabled() && ShizukuHelper.hasPermission()) {
            ShizukuHelper.ensureBound(activity);
        }
        syncShowTouchesSwitch();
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
}
