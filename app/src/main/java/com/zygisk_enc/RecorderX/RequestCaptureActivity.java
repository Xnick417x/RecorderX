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
import android.os.Build;
import android.os.Bundle;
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
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import java.util.Locale;

// Transparent bridge launching MediaProjection and runtime permission prompts
public class RequestCaptureActivity extends Activity {
    public static final String ACTION_REQUEST_CAMERA = "com.zygisk_enc.RecorderX.ACTION_REQUEST_CAMERA";
    public static final String ACTION_ACCESSIBILITY_DISCLOSURE = "com.zygisk_enc.RecorderX.ACTION_ACCESSIBILITY_DISCLOSURE";
    private static final int REQUEST_CODE = 2000;
    private static final int REQUEST_CODE_CAMERA = 2001;
    private static final int REQUEST_CODE_NOTIF = 2002;
    private static boolean isRequesting = false;
    private boolean ownsProjectionRequest = false;
    private int overrideResolution = -1;

    interface PermissionChecker {
        boolean hasPermission(Context context, String permission);
    }

    private static final PermissionChecker DEFAULT_PERMISSION_CHECKER =
            (context, permission) -> ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED;
    private static volatile PermissionChecker permissionChecker = DEFAULT_PERMISSION_CHECKER;

    public static boolean isRequesting() {
        return isRequesting;
    }

    @VisibleForTesting
    static void setPermissionCheckerForTesting(@Nullable PermissionChecker checker) {
        permissionChecker = checker != null ? checker : DEFAULT_PERMISSION_CHECKER;
    }

    @VisibleForTesting
    static void resetForTesting() {
        isRequesting = false;
        permissionChecker = DEFAULT_PERMISSION_CHECKER;
    }

    @VisibleForTesting
    static boolean isRequestingForTesting() {
        return isRequesting;
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleManager.updateResources(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        overridePendingTransition(0, 0);
        super.onCreate(savedInstanceState);

        String action = getIntent() != null ? getIntent().getAction() : null;
        if (savedInstanceState != null) {
            overrideResolution = savedInstanceState.getInt(RecorderService.EXTRA_OVERRIDE_RESOLUTION, -1);
        } else if (getIntent() != null) {
            overrideResolution = getIntent().getIntExtra(RecorderService.EXTRA_OVERRIDE_RESOLUTION, -1);
        }
        if (ACTION_ACCESSIBILITY_DISCLOSURE.equals(action)) {
            showAccessibilityDisclosureDialog();
            return;
        }
        if (ACTION_REQUEST_CAMERA.equals(action)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (!permissionChecker.hasPermission(this, Manifest.permission.CAMERA)) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CODE_CAMERA);
                    return;
                }
            }
            enableAndShowCamera();
            finish();
            return;
        }
        
        if (isRequesting || RecorderService.isRecording()) {
            finish();
            return;
        }

        isRequesting = true;
        ownsProjectionRequest = true;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !permissionChecker.hasPermission(this, Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_CODE_NOTIF);
            return;
        }
        launchProjectionIntent();
    }

    private void showAccessibilityDisclosureDialog() {
        int accent = GlassStyleHelper.getActiveAccentColor(this);
        int pad = GlassStyleHelper.dpToPx(this, 18f);
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(GlassStyleHelper.createThemedOverlayDrawable(this, 20f, accent));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(getString(R.string.dialog_accessibility_disclosure_title).toUpperCase(Locale.ROOT));
        tvTitle.setTextColor(accent);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvTitle.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = GlassStyleHelper.dpToPx(this, 12f);
        card.addView(tvTitle, tlp);

        ScrollView scroll = new ScrollView(this);
        TextView body = new TextView(this);
        body.setText(R.string.dialog_accessibility_disclosure_message);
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

        TextView btnDecline = createDisclosureButton(getString(R.string.btn_decline), accent, false, v -> {
            dlg.dismiss();
            finish();
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dlp.rightMargin = GlassStyleHelper.dpToPx(this, 8f);
        btnRow.addView(btnDecline, dlp);

        TextView btnAccept = createDisclosureButton(getString(R.string.btn_accept), accent, true, v -> {
            dlg.dismiss();
            try {
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception ignored) {}
            finish();
        });
        btnRow.addView(btnAccept, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow);

        dlg.setContentView(card);
        dlg.setOnDismissListener(d -> {
            if (!isFinishing()) {
                finish();
            }
        });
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
        dlg.show();
    }

    private TextView createDisclosureButton(String label, int accent, boolean primary, View.OnClickListener onClick) {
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
            double lum = (0.299 * Color.red(accent) + 0.587 * Color.green(accent) + 0.114 * Color.blue(accent)) / 255.0;
            btn.setTextColor(lum > 0.52 ? 0xFF06090F : Color.WHITE);
        } else {
            bg.setColor(GlassStyleHelper.withAlpha(accent, 22));
            bg.setStroke(Math.max(1, GlassStyleHelper.dpToPx(this, 1.1f)), GlassStyleHelper.withAlpha(accent, 150));
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private void launchProjectionIntent() {
        MediaProjectionManager projectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (projectionManager != null) {
            SettingsManager sm = new SettingsManager(this);
            ShizukuHelper.syncProjectMediaNow(this, sm.getCaptureMode());
            Intent captureIntent = sm.createCaptureIntent(projectionManager);
            captureIntent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivityForResult(captureIntent, REQUEST_CODE);
        } else {
            ownsProjectionRequest = false;
            isRequesting = false;
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (ownsProjectionRequest) {
            ownsProjectionRequest = false;
            isRequesting = false;
        }
        if (requestCode == REQUEST_CODE && resultCode == RESULT_OK && data != null) {
            // Permission granted, start the service
            RecorderService.setProjectionData(resultCode, data);
            Intent serviceIntent = new Intent(this, RecorderService.class);
            serviceIntent.setAction(RecorderService.ACTION_START);
            serviceIntent.putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode);
            serviceIntent.putExtra(RecorderService.EXTRA_DATA, data);
            if (overrideResolution != -1) {
                serviceIntent.putExtra(RecorderService.EXTRA_OVERRIDE_RESOLUTION, overrideResolution);
            }
            ContextCompat.startForegroundService(this, serviceIntent);
            finish();
            overridePendingTransition(0, 0);
        } else {
            // Cancelled or denied
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                enableAndShowCamera();
            } else {
                Toast.makeText(getApplicationContext(), R.string.toast_camera_permission_required, Toast.LENGTH_SHORT).show();
            }
            finish();
        } else if (requestCode == REQUEST_CODE_NOTIF) {
            launchProjectionIntent();
        }
    }

    private void enableAndShowCamera() {
        Context appContext = getApplicationContext();
        SettingsManager settingsManager = new SettingsManager(appContext);
        settingsManager.setCameraOverlayEnabled(true);

        if (RecorderService.isRecording()) {
            CameraOverlayController.getInstance(appContext).show();
            RecorderService service = RecorderService.getInstance();
            if (service != null) {
                service.updateCameraState();
            }
            Toast.makeText(appContext, R.string.toast_camera_on, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(appContext, R.string.toast_camera_armed, Toast.LENGTH_SHORT).show();
        }
        ControlCenterWidgetProvider.updateAllWidgets(appContext);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (overrideResolution != -1) {
            outState.putInt(RecorderService.EXTRA_OVERRIDE_RESOLUTION, overrideResolution);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (ownsProjectionRequest && (!isChangingConfigurations() || isFinishing())) {
            ownsProjectionRequest = false;
            isRequesting = false;
        }
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
