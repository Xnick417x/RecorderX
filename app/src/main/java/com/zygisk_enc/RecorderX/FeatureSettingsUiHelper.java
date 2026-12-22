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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;

// Helper for Shizuku actions, crop selector launch, and Facecam customization dialog
public class FeatureSettingsUiHelper {
    private final Activity activity;
    private final SettingsManager settings;
    private ShizukuHelper.StatusListener shizukuListener;
    private Runnable onStatusChanged;

    public FeatureSettingsUiHelper(Activity activity, SettingsManager settings) {
        this.activity = activity;
        this.settings = settings;
    }

    public void init(Runnable onStatusChanged) {
        this.onStatusChanged = onStatusChanged;
        shizukuListener = () -> activity.runOnUiThread(() -> {
            if (this.onStatusChanged != null) {
                this.onStatusChanged.run();
            }
        });
        ShizukuHelper.addStatusListener(shizukuListener);
        ShizukuHelper.init(activity);
        ShizukuHelper.autoEnableIfPermitted(activity);
    }

    public void onResume() {
        ShizukuHelper.init(activity);
        ShizukuHelper.autoEnableIfPermitted(activity);
        if (onStatusChanged != null) {
            onStatusChanged.run();
        }
    }

    public void onDestroy() {
        if (shizukuListener != null) {
            ShizukuHelper.removeStatusListener(shizukuListener);
            shizukuListener = null;
        }
    }

    public void openCropAreaSelector(Runnable onUpdated) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(activity)) {
            Toast.makeText(activity, R.string.toast_crop_overlay_permission, Toast.LENGTH_LONG).show();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(intent);
            } catch (Exception ignored) {}
            return;
        }
        CropAreaOverlayController.getInstance(activity).showSelector(() -> {
            Toast.makeText(activity, R.string.toast_crop_area_saved, Toast.LENGTH_SHORT).show();
            if (onUpdated != null) {
                onUpdated.run();
            }
        });
    }

    public void handleShizukuAction() {
        if (!ShizukuHelper.isAvailable()) {
            Toast.makeText(activity, R.string.toast_shizuku_not_running, Toast.LENGTH_SHORT).show();
            notifyStatusChanged();
            return;
        }
        if (ShizukuHelper.isActive(activity)) {
            ShizukuHelper.disconnect(activity);
            Toast.makeText(activity, R.string.toast_shizuku_disconnected, Toast.LENGTH_SHORT).show();
            notifyStatusChanged();
            return;
        }
        if (ShizukuHelper.hasPermission()) {
            settings.setShizukuDisconnectedByUser(false);
            settings.setShizukuEnabled(true);
            ShizukuHelper.ensureBound(activity);
            ShizukuHelper.grantElevatedPermissionsAsync(activity);
            Toast.makeText(activity, R.string.toast_shizuku_granted, Toast.LENGTH_SHORT).show();
            notifyStatusChanged();
            return;
        }
        if (!ShizukuHelper.requestPermission(activity)) {
            Toast.makeText(activity, R.string.toast_shizuku_not_running, Toast.LENGTH_SHORT).show();
        }
    }

    public String getFacecamSummaryText() {
        CameraOverlayController cam = CameraOverlayController.getInstance(activity);
        String lens = cam.isFrontCamera()
                ? activity.getString(R.string.camera_front)
                : activity.getString(R.string.camera_back);
        return lens + " • " + shapeLabel(cam.getCurrentShape())
                + " • " + cam.getCurrentSizeDp() + "dp • " + cam.getOpacityPercent() + "%";
    }

    public void showFacecamCustomizeDialog(Runnable onUpdated) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        CameraOverlayController cam = CameraOverlayController.getInstance(activity);
        int accent = GlassStyleHelper.getActiveAccentColor(activity);
        boolean isFrost = GlassStyleHelper.isFrostFlavor(activity);
        float d = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(22 * d);
        int textPrimary = Color.WHITE;
        int trackInactive = Color.parseColor("#2A3240");

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(GlassStyleHelper.createThemedOverlayDrawable(activity, 20f, accent));

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(activity.getString(R.string.facecam_dialog_title).toUpperCase());
        tvTitle.setTextColor(accent);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tvTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        tvTitle.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = Math.round(14 * d);
        card.addView(tvTitle, titleLp);

        card.addView(makeDialogLabel(activity.getString(R.string.facecam_shape_label), accent));
        int[] shapes = {
                CameraOverlayController.SHAPE_CIRCLE,
                CameraOverlayController.SHAPE_ROUNDED_RECT,
                CameraOverlayController.SHAPE_SQUARE,
                CameraOverlayController.SHAPE_PORTRAIT,
                CameraOverlayController.SHAPE_LANDSCAPE
        };
        TextView[] shapeButtons = new TextView[shapes.length];
        LinearLayout shapeRowTop = new LinearLayout(activity);
        shapeRowTop.setOrientation(LinearLayout.HORIZONTAL);
        shapeRowTop.setClipChildren(false);
        shapeRowTop.setClipToPadding(false);
        LinearLayout shapeRowBottom = new LinearLayout(activity);
        shapeRowBottom.setOrientation(LinearLayout.HORIZONTAL);
        shapeRowBottom.setClipChildren(false);
        shapeRowBottom.setClipToPadding(false);
        for (int i = 0; i < shapes.length; i++) {
            final int shapeVal = shapes[i];
            TextView chip = makeChipButton(shapeLabel(shapeVal), cam.getCurrentShape() == shapeVal, accent, isFrost);
            shapeButtons[i] = chip;
            boolean topRow = i < 3;
            int colIdx = topRow ? i : (i - 3);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginStart(colIdx == 0 ? 0 : Math.round(6 * d));
            chip.setOnClickListener(v -> {
                cam.setShape(shapeVal);
                for (int j = 0; j < shapeButtons.length; j++) {
                    styleChipButton(shapeButtons[j], shapes[j] == shapeVal, accent, isFrost);
                }
                if (onUpdated != null) onUpdated.run();
            });
            (topRow ? shapeRowTop : shapeRowBottom).addView(chip, lp);
        }
        LinearLayout.LayoutParams topRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        topRowLp.bottomMargin = Math.round(8 * d);
        card.addView(shapeRowTop, topRowLp);
        LinearLayout.LayoutParams botRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        botRowLp.bottomMargin = Math.round(12 * d);
        card.addView(shapeRowBottom, botRowLp);

        card.addView(makeDialogLabel(activity.getString(R.string.facecam_lens_label), accent));
        LinearLayout lensRow = new LinearLayout(activity);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnFront = makeChipButton(activity.getString(R.string.camera_front), cam.isFrontCamera(), accent, isFrost);
        TextView btnBack = makeChipButton(activity.getString(R.string.camera_back), !cam.isFrontCamera(), accent, isFrost);
        LinearLayout.LayoutParams frontLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        frontLp.setMarginEnd(Math.round(6 * d));
        frontLp.bottomMargin = Math.round(12 * d);
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        backLp.setMarginStart(Math.round(6 * d));
        backLp.bottomMargin = Math.round(12 * d);
        btnFront.setOnClickListener(v -> {
            cam.setFrontCamera(true);
            styleChipButton(btnFront, true, accent, isFrost);
            styleChipButton(btnBack, false, accent, isFrost);
            if (onUpdated != null) onUpdated.run();
        });
        btnBack.setOnClickListener(v -> {
            cam.setFrontCamera(false);
            styleChipButton(btnFront, false, accent, isFrost);
            styleChipButton(btnBack, true, accent, isFrost);
            if (onUpdated != null) onUpdated.run();
        });
        lensRow.addView(btnFront, frontLp);
        lensRow.addView(btnBack, backLp);
        card.addView(lensRow);

        TextView tvSize = makeDialogLabel(activity.getString(R.string.facecam_size_label, cam.getCurrentSizeDp()), accent);
        card.addView(tvSize);
        Slider sizeSlider = makeDialogSlider(80f, 240f, 10f, cam.getCurrentSizeDp(), accent, trackInactive, isFrost);
        sizeSlider.addOnChangeListener((s, value, fromUser) -> {
            int dp = Math.round(value);
            tvSize.setText(activity.getString(R.string.facecam_size_label, dp).toUpperCase());
            if (fromUser) {
                cam.setSize(dp);
                if (onUpdated != null) onUpdated.run();
            }
        });
        card.addView(sizeSlider);

        TextView tvOpacity = makeDialogLabel(activity.getString(R.string.facecam_opacity_label, cam.getOpacityPercent()), accent);
        card.addView(tvOpacity);
        Slider opacitySlider = makeDialogSlider(30f, 100f, 5f, cam.getOpacityPercent(), accent, trackInactive, isFrost);
        opacitySlider.addOnChangeListener((s, value, fromUser) -> {
            int pct = Math.round(value);
            tvOpacity.setText(activity.getString(R.string.facecam_opacity_label, pct).toUpperCase());
            if (fromUser) {
                cam.setOpacityPercent(pct);
                if (onUpdated != null) onUpdated.run();
            }
        });
        card.addView(opacitySlider);

        SwitchMaterial swBorder = makeDialogSwitch(
                activity.getString(R.string.facecam_border_label), cam.isBorderEnabled(), accent, textPrimary);
        swBorder.setOnCheckedChangeListener((btn, checked) -> cam.setBorderEnabled(checked));
        card.addView(swBorder);

        SwitchMaterial swLock = makeDialogSwitch(
                activity.getString(R.string.facecam_lock_label), cam.isPositionLocked(), accent, textPrimary);
        swLock.setOnCheckedChangeListener((btn, checked) -> cam.setPositionLocked(checked));
        card.addView(swLock);

        LinearLayout footerRow = new LinearLayout(activity);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = Math.round(14 * d);

        TextView btnReset = makeChipButton(activity.getString(R.string.btn_reset).toUpperCase(), false, accent, isFrost);
        btnReset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnReset.setPadding(Math.round(14 * d), Math.round(11 * d), Math.round(14 * d), Math.round(11 * d));
        btnReset.setOnClickListener(v -> {
            cam.resetDefaults();
            for (int j = 0; j < shapeButtons.length; j++) {
                styleChipButton(shapeButtons[j], shapes[j] == cam.getCurrentShape(), accent, isFrost);
            }
            styleChipButton(btnFront, cam.isFrontCamera(), accent, isFrost);
            styleChipButton(btnBack, !cam.isFrontCamera(), accent, isFrost);
            sizeSlider.setValue(cam.getCurrentSizeDp());
            tvSize.setText(activity.getString(R.string.facecam_size_label, cam.getCurrentSizeDp()).toUpperCase());
            opacitySlider.setValue(cam.getOpacityPercent());
            tvOpacity.setText(activity.getString(R.string.facecam_opacity_label, cam.getOpacityPercent()).toUpperCase());
            swBorder.setChecked(cam.isBorderEnabled());
            swLock.setChecked(cam.isPositionLocked());
            if (onUpdated != null) onUpdated.run();
        });
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        resetLp.setMarginEnd(Math.round(8 * d));
        footerRow.addView(btnReset, resetLp);

        TextView btnDone = makeChipButton(activity.getString(R.string.btn_done).toUpperCase(), true, accent, isFrost);
        btnDone.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        btnDone.setPadding(Math.round(14 * d), Math.round(11 * d), Math.round(14 * d), Math.round(11 * d));
        btnDone.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f);
        footerRow.addView(btnDone, doneLp);
        card.addView(footerRow, footerLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setPadding(Math.round(16 * d), Math.round(16 * d), Math.round(16 * d), Math.round(16 * d));
        scroll.addView(card);
        dialog.setContentView(scroll);

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setDimAmount(0.68f);
            if (isFrost && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                WindowManager.LayoutParams attrs = dialog.getWindow().getAttributes();
                attrs.setBlurBehindRadius(Math.round(16 * d));
                dialog.getWindow().setAttributes(attrs);
            }
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
            lp.copyFrom(dialog.getWindow().getAttributes());
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            dialog.getWindow().setAttributes(lp);
        }

        View rootView = activity.findViewById(android.R.id.content);
        if (isFrost && rootView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rootView.setRenderEffect(RenderEffect.createBlurEffect(15f, 15f, Shader.TileMode.CLAMP));
        }
        dialog.setOnDismissListener(dlg -> {
            if (rootView != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                rootView.setRenderEffect(null);
            }
            if (onUpdated != null) onUpdated.run();
        });
        dialog.show();
    }

    private void notifyStatusChanged() {
        if (onStatusChanged != null) {
            onStatusChanged.run();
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

    private Slider makeDialogSlider(
            float from,
            float to,
            float step,
            float current,
            int accent,
            int trackInactive,
            boolean isFrost) {
        Slider slider = new Slider(activity);
        slider.setValueFrom(from);
        slider.setValueTo(to);
        slider.setStepSize(step);
        float clamped = Math.max(from, Math.min(to, Math.round((current - from) / step) * step + from));
        slider.setValue(clamped);
        slider.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        slider.setTrackActiveTintList(ColorStateList.valueOf(accent));
        slider.setTrackInactiveTintList(ColorStateList.valueOf(trackInactive));
        if (isFrost) {
            GlassStyleHelper.applySliderGlassAccent(slider, accent, true);
        }
        return slider;
    }

    private SwitchMaterial makeDialogSwitch(String label, boolean checked, int accent, int textPrimary) {
        SwitchMaterial sw = new SwitchMaterial(activity);
        sw.setText(label);
        sw.setTextColor(textPrimary);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sw.setChecked(checked);
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        sw.setTrackTintList(new ColorStateList(states, new int[]{accent, Color.parseColor("#2A3240")}));
        sw.setThumbTintList(new ColorStateList(states, new int[]{Color.WHITE, Color.parseColor("#CBD5E1")}));
        return sw;
    }

    private TextView makeDialogLabel(String text, int accent) {
        TextView tv = new TextView(activity);
        tv.setText(text.toUpperCase());
        tv.setTextColor(accent);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setLetterSpacing(0.06f);
        float d = activity.getResources().getDisplayMetrics().density;
        tv.setPadding(0, Math.round(4 * d), 0, Math.round(6 * d));
        return tv;
    }

    private TextView makeChipButton(String text, boolean selected, int accent, boolean isFrost) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        float d = activity.getResources().getDisplayMetrics().density;
        tv.setPadding(Math.round(10 * d), Math.round(10 * d), Math.round(10 * d), Math.round(10 * d));
        styleChipButton(tv, selected, accent, isFrost);
        return tv;
    }

    private int contrastTextOn(int bgColor) {
        double lum = (0.299 * Color.red(bgColor) + 0.587 * Color.green(bgColor) + 0.114 * Color.blue(bgColor)) / 255.0;
        return lum > 0.52 ? 0xFF06090F : Color.WHITE;
    }

    private void styleChipButton(TextView tv, boolean selected, int accent, boolean isFrost) {
        float d = activity.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(12 * d);
        if (selected) {
            bg.setColor(accent);
            tv.setTextColor(contrastTextOn(accent));
        } else {
            bg.setColor(GlassStyleHelper.withAlpha(accent, 18));
            bg.setStroke(Math.max(1, Math.round(1.3f * d)), GlassStyleHelper.withAlpha(accent, 140));
            tv.setTextColor(accent);
        }
        tv.setBackground(bg);
    }
}
