package com.zygisk_enc.RecorderX;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public class FloatingController {
    private final Context context;
    private final WindowManager windowManager;
    private final RecorderService service;
    private final int bubbleSize;
    
    private FrameLayout rootLayout;
    private WindowManager.LayoutParams params;
    
    private FrameLayout bubbleView;
    private DraggableMenu menuView;
    private android.widget.TextView tvTimer;
    private android.widget.TextView tvBubbleTimer;
    private ImageView btnMic;
    private ImageView btnPause;
    private ImageView btnRecordStop;
    private ImageView btnScreenshot;
    private ImageView btnCamera;
    private ImageView btnLayout;
    private ImageView btnGear;
    private CameraOverlayController cameraController;
    private View cameraPopupView;
    private BrushController brushController;
    private boolean isExpanded = false;
    private boolean isShowing = false;
    private boolean isRecordingActive = false;
    private volatile boolean isHidden = false;
    private volatile boolean isDismissed = false;

    private final SettingsManager settings;
    private View dismissTargetView;
    private final int dismissSize;

    private static final int BUTTON_DP = 40;
    private static final int GLYPH_DP = 24;
    private static final int MIN_BUTTON_DP = 28;
    private final java.util.List<ImageView> menuButtons = new java.util.ArrayList<>();

    private final android.os.Handler timerHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing) return;
            if (!isExpanded && !isRecordingActive) return;
            long durationMs = service.getActiveRecordingDurationMs();
            long seconds = (durationMs / 1000) % 60;
            long minutes = (durationMs / (1000 * 60)) % 60;
            long hours = (durationMs / (1000 * 60 * 60)) % 24;

            String timeStr;
            if (hours > 0) {
                timeStr = String.format(java.util.Locale.getDefault(), "%02d:%02d:%02d", hours, minutes, seconds);
            } else {
                timeStr = String.format(java.util.Locale.getDefault(), "%02d:%02d", minutes, seconds);
            }
            if (isExpanded && tvTimer != null) {
                tvTimer.setText(timeStr);
            }
            if (tvBubbleTimer != null && isRecordingActive) {
                String compact = hours > 0
                        ? String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
                        : timeStr;
                tvBubbleTimer.setText(compact);
            }
            timerHandler.postDelayed(this, 1000);
        }
    };
    
    public FloatingController(RecorderService service) {
        this.service = service;
        this.context = service;
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.bubbleSize = dpToPx(40);
        this.settings = new SettingsManager(service);
        this.dismissSize = dpToPx(64);
    }
    
    @SuppressLint("ClickableViewAccessibility")
    public void show() {
        isDismissed = false;
        isHidden = false;
        if (rootLayout != null) {
            rootLayout.setVisibility(View.VISIBLE);
        }
        if (isShowing) {
            if (isExpanded || isRecordingActive) {
                timerHandler.removeCallbacks(timerRunnable);
                timerHandler.post(timerRunnable);
            }
            return;
        }
        
        if (rootLayout == null) {
            int layoutType;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                layoutType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                layoutType = WindowManager.LayoutParams.TYPE_PHONE;
            }
            
            params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            );
            
            // Restore saved position or default to the right side
            android.content.SharedPreferences prefs = context.getSharedPreferences("floating_bubble_prefs", Context.MODE_PRIVATE);
            boolean hasSaved = prefs.getBoolean("bubble_has_saved", false);
            if (hasSaved) {
                params.gravity = prefs.getInt("bubble_gravity", Gravity.TOP | Gravity.START);
                params.x = prefs.getInt("bubble_x", 100);
                params.y = prefs.getInt("bubble_y", 500);
            } else {
                params.gravity = Gravity.TOP | Gravity.END;
                params.x = 0; // Snap to the right edge
                params.y = dpToPx(150); // Initial vertical position
            }
            
            rootLayout = new FrameLayout(context);
            
            // 1. Bubble View (App Logo Only — no outer glass ring)
            int accentColor = getAccentColor();
            bubbleView = new FrameLayout(context);
            FrameLayout.LayoutParams bubbleParams = new FrameLayout.LayoutParams(bubbleSize, bubbleSize);
            bubbleView.setLayoutParams(bubbleParams);
            bubbleView.setBackground(null);
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                bubbleView.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, android.graphics.Outline outline) {
                        int w = view.getWidth();
                        int h = view.getHeight();
                        if (w > 0 && h > 0) {
                            outline.setOval(0, 0, w, h);
                        }
                    }
                });
                bubbleView.setElevation(dpToPx(6));
            }
            
            ImageView icon = new ImageView(context);
            FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            );
            icon.setLayoutParams(iconParams);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImageResource(R.mipmap.ic_launcher);
            icon.setAlpha(0.8f);
            bubbleView.addView(icon);

            tvBubbleTimer = new android.widget.TextView(context);
            FrameLayout.LayoutParams btParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
            );
            btParams.bottomMargin = dpToPx(2);
            tvBubbleTimer.setLayoutParams(btParams);
            tvBubbleTimer.setGravity(Gravity.CENTER);
            tvBubbleTimer.setSingleLine(true);
            tvBubbleTimer.setIncludeFontPadding(false);
            tvBubbleTimer.setTextColor(Color.WHITE);
            tvBubbleTimer.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f);
            tvBubbleTimer.setTypeface(android.graphics.Typeface.create(
                android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD));
            tvBubbleTimer.setShadowLayer(2f, 0f, 1f, 0xCC000000);
            tvBubbleTimer.setText("00:00");
            tvBubbleTimer.setVisibility(isRecordingActive ? View.VISIBLE : View.GONE);
            bubbleView.addView(tvBubbleTimer);
            
            // 2. Menu View (Frosted Liquid-Glass Controls)
            menuView = new DraggableMenu(context);
            menuView.setOrientation(LinearLayout.HORIZONTAL);
            menuView.setVisibility(View.GONE);
            menuView.setBackground(GlassStyleHelper.createOverlayGlassDrawable(context, 28f, accentColor, false));
            menuView.setPadding(dpToPx(4), dpToPx(4), dpToPx(4), dpToPx(4));
            
            // Create Timer TextView inside a glass pill
            tvTimer = new android.widget.TextView(context);
            LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            );
            timerParams.gravity = Gravity.CENTER_VERTICAL;
            timerParams.setMargins(dpToPx(8), 0, dpToPx(8), 0);
            tvTimer.setLayoutParams(timerParams);
            tvTimer.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 14f, accentColor, false));
            tvTimer.setPadding(dpToPx(8), dpToPx(2), dpToPx(8), dpToPx(2));
            tvTimer.setTextColor(Color.parseColor("#E6FFFFFF"));
            tvTimer.setTextSize(14f);
            tvTimer.setGravity(Gravity.CENTER);
            tvTimer.setTypeface(android.graphics.Typeface.MONOSPACE);
            tvTimer.setText("00:00");

            menuButtons.clear();
            
            btnPause = createMenuButton(new PauseIconDrawable(service.isPaused()), v -> {
                if (service.isPaused()) {
                    service.resumeRecording();
                    ((ImageView) v).setImageDrawable(new PauseIconDrawable(false));
                } else {
                    service.pauseRecording();
                    ((ImageView) v).setImageDrawable(new PauseIconDrawable(true));
                }
            });
            
            btnRecordStop = createMenuButton(new RecordIconDrawable(), v -> {
                if (isRecordingActive) {
                    service.stopRecordingExternally();
                } else {
                    collapse();
                    service.requestStartRecording();
                }
            });
            
            btnScreenshot = createMenuButton(new ScreenshotIconDrawable(), v -> {
                collapse();
                if (rootLayout != null) {
                    rootLayout.setVisibility(View.GONE);
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                    service.takeScreenshot(() -> {
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            if (rootLayout != null) {
                                rootLayout.setVisibility(View.VISIBLE);
                                bubbleView.setScaleX(0.5f);
                                bubbleView.setScaleY(0.5f);
                                bubbleView.setAlpha(0f);
                                bubbleView.animate()
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .alpha(1f)
                                    .setDuration(150)
                                    .start();
                            }
                        });
                    });
                }, 250);
            });
            
            btnMic = createMenuButton(new MicIconDrawable(service.isMicMuted()), v -> {
                RecorderAccessibilityService accessService = RecorderAccessibilityService.getInstance();
                if (accessService != null) {
                    // Accessibility service active — toggle mic normally
                    boolean nextMuted = !service.isMicMuted();
                    service.setMicMuted(nextMuted);
                    ((ImageView) v).setImageDrawable(new MicIconDrawable(nextMuted));
                } else {
                    // Accessibility service not enabled — guide user to enable it
                    android.widget.Toast.makeText(context,
                            R.string.toast_accessibility_permission_mic,
                            android.widget.Toast.LENGTH_SHORT).show();
                    try {
                        android.content.Intent intent = new android.content.Intent(
                                android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(intent);
                    } catch (Exception e) {
                        android.util.Log.e("FloatingController", "Could not open accessibility settings", e);
                    }
                }
            });
            
            ImageView btnBrush = createMenuButton(new BrushController.BrushIconDrawable(), v -> {
                if (isExpanded) {
                    dismissFacecamPopup();
                    timerHandler.removeCallbacks(timerRunnable);
                    isExpanded = false;
                    menuView.setVisibility(View.GONE);
                }
                hideTemporarilyForOverlay();
                if (brushController == null) {
                    brushController = new BrushController(context, () -> {
                        timerHandler.post(() -> {
                            if (isDismissed) return;
                            if (bubbleView != null) {
                                bubbleView.setVisibility(View.VISIBLE);
                                bubbleView.setScaleX(1f);
                                bubbleView.setScaleY(1f);
                                bubbleView.setAlpha(getCollapsedBubbleAlpha());
                            }
                            if (!isHidden) {
                                show();
                            }
                        });
                    });
                    brushController.setCameraTouchDelegate(new DrawingOverlayView.CameraTouchDelegate() {
                        @Override
                        public boolean isCameraShowing() {
                            return cameraController != null && cameraController.isShowing();
                        }

                        @Override
                        public boolean isCameraHit(float rawX, float rawY) {
                            return cameraController != null && cameraController.containsPoint(rawX, rawY);
                        }

                        @Override
                        public Path getCameraClipPath(float drawingViewScreenX, float drawingViewScreenY) {
                            return cameraController != null ? cameraController.getClipPath(drawingViewScreenX, drawingViewScreenY) : null;
                        }

                        @Override
                        public boolean onCameraTouchEvent(MotionEvent event) {
                            return cameraController != null && cameraController.handleTouchEvent(event);
                        }
                    });
                }
                brushController.show();
            });

            btnLayout = createMenuButton(new RotateIconDrawable(settings.isBubbleMenuVertical()), v -> {
                boolean nextVertical = !settings.isBubbleMenuVertical();
                settings.setBubbleMenuVertical(nextVertical);
                ((ImageView) v).setImageDrawable(new RotateIconDrawable(nextVertical));
                applyMenuOrientation();
                windowManager.updateViewLayout(rootLayout, params);
            });

            btnGear = createMenuButton(new GearIconDrawable(), v -> {
                collapse();
                service.openMainApp();
            });

            ImageView btnCollapse = createMenuButton(new CloseIconDrawable(), v -> {
                collapse();
            });
            
            boolean initialCamActive = CameraOverlayController.isOverlayShowing() ||
                    settings.isCameraOverlayEnabled();
            btnCamera = createMenuButton(new CameraIconDrawable(initialCamActive, getAccentColor()), v -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    context.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    try {
                        Intent intent = new Intent(context, RequestCaptureActivity.class);
                        intent.setAction(RequestCaptureActivity.ACTION_REQUEST_CAMERA);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        context.startActivity(intent);
                        collapse();
                    } catch (Exception ignored) {}
                    return;
                }

                if (cameraController == null) {
                    cameraController = CameraOverlayController.getInstance(context);
                }

                if (cameraController.isShowing()) {
                    cameraController.dismiss();
                    ((ImageView) v).setImageDrawable(new CameraIconDrawable(false, getAccentColor()));
                } else {
                    cameraController.show();
                    ((ImageView) v).setImageDrawable(new CameraIconDrawable(true, getAccentColor()));
                }
                settings.setCameraOverlayEnabled(cameraController.isShowing());
                ControlCenterWidgetProvider.updateAllWidgets(context);
            });

            btnCamera.setOnLongClickListener(v -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    context.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    try {
                        Intent intent = new Intent(context, RequestCaptureActivity.class);
                        intent.setAction(RequestCaptureActivity.ACTION_REQUEST_CAMERA);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_NO_USER_ACTION
                                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        context.startActivity(intent);
                        collapse();
                    } catch (Exception ignored) {}
                    return true;
                }
                if (cameraController == null) {
                    cameraController = CameraOverlayController.getInstance(context);
                }
                if (!cameraController.isShowing()) {
                    cameraController.show();
                    btnCamera.setImageDrawable(new CameraIconDrawable(true, getAccentColor()));
                    settings.setCameraOverlayEnabled(true);
                    ControlCenterWidgetProvider.updateAllWidgets(context);
                }
                showFacecamPopup();
                return true;
            });

            menuView.addView(tvTimer);
            menuView.addView(btnRecordStop);
            menuView.addView(btnPause);
            menuView.addView(btnMic);
            menuView.addView(btnCamera);
            menuView.addView(btnScreenshot);
            menuView.addView(btnBrush);
            menuView.addView(btnLayout);
            menuView.addView(btnGear);
            menuView.addView(btnCollapse);

            applyMenuOrientation();
            
            rootLayout.addView(bubbleView);
            rootLayout.addView(menuView);
            
            // Listen for touch outside window to collapse automatically
            rootLayout.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    if (isExpanded) {
                        collapse();
                    }
                    return true;
                }
                return false;
            });
            
            bubbleView.setOnTouchListener(new View.OnTouchListener() {
                private int initialX;
                private int initialY;
                private float initialTouchX;
                private float initialTouchY;
                private long touchStartTime;
                private boolean isDragging;
                
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    switch (event.getAction()) {
                        case MotionEvent.ACTION_DOWN:
                            // Convert back to START-relative coordinates if currently END-aligned
                            if (params.gravity == (Gravity.TOP | Gravity.END)) {
                                Point screenSize = getScreenSize();
                                params.x = screenSize.x - params.x - bubbleSize;
                                params.gravity = Gravity.TOP | Gravity.START;
                                windowManager.updateViewLayout(rootLayout, params);
                            }
                            initialX = params.x;
                            initialY = params.y;
                            initialTouchX = event.getRawX();
                            initialTouchY = event.getRawY();
                            touchStartTime = System.currentTimeMillis();
                            isDragging = false;
                            return true;
                            
                        case MotionEvent.ACTION_MOVE:
                            int targetX = initialX + (int) (event.getRawX() - initialTouchX);
                            int targetY = initialY + (int) (event.getRawY() - initialTouchY);
                            if (!isDragging
                                    && (Math.abs(event.getRawX() - initialTouchX) > dpToPx(6)
                                     || Math.abs(event.getRawY() - initialTouchY) > dpToPx(6))) {
                                isDragging = true;
                                showDismissTarget();
                            }
                            params.x = clampX(targetX, bubbleSize);
                            params.y = clampY(targetY, bubbleSize);
                            windowManager.updateViewLayout(rootLayout, params);
                            return true;

                        case MotionEvent.ACTION_CANCEL:
                            isDragging = false;
                            hideDismissTarget();
                            return true;
                            
                        case MotionEvent.ACTION_UP:
                            if (isDragging && isOverDismissTarget(event.getRawX(), event.getRawY())) {
                                isDragging = false;
                                hideDismissTarget();
                                service.dismissBubble();
                                return true;
                            }
                            isDragging = false;
                            hideDismissTarget();
                            long duration = System.currentTimeMillis() - touchStartTime;
                            float diffX = Math.abs(event.getRawX() - initialTouchX);
                            float diffY = Math.abs(event.getRawY() - initialTouchY);
                            
                            // Decide side of screen and snap gravity configuration
                            Point screenSize = getScreenSize();
                            boolean isRightHalf = (params.x + bubbleSize / 2) > (screenSize.x / 2);
                            
                            if (isRightHalf) {
                                params.gravity = Gravity.TOP | Gravity.END;
                                params.x = screenSize.x - params.x - bubbleSize;
                            } else {
                                params.gravity = Gravity.TOP | Gravity.START;
                            }
                            windowManager.updateViewLayout(rootLayout, params);
                            persistBubblePosition();
                            
                            if (duration < 200 && diffX < 10 && diffY < 10) {
                                if (brushController != null && brushController.isMinimised()) {
                                    bubbleView.setVisibility(View.GONE);
                                    brushController.show();
                                } else {
                                    expand();
                                }
                            }
                            return true;
                    }
                    return false;
                }
            });
        }
        
        try {
            windowManager.addView(rootLayout, params);
        } catch (Exception e) {
            android.util.Log.e("FloatingController", "Overlay window rejected by the system", e);
            return;
        }
        isShowing = true;
        if (isExpanded || isRecordingActive) {
            timerHandler.removeCallbacks(timerRunnable);
            timerHandler.post(timerRunnable);
        }
    }
    
    private ImageView createMenuButton(Drawable iconDrawable, View.OnClickListener listener) {
        ImageView button = new ImageView(context);
        button.setLayoutParams(new LinearLayout.LayoutParams(dpToPx(BUTTON_DP), dpToPx(BUTTON_DP)));
        button.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 19f, getAccentColor(), false));
        button.setImageDrawable(iconDrawable);
        button.setAlpha(0.88f);
        button.setOnClickListener(listener);
        menuButtons.add(button);
        return button;
    }

    // Button and glyph sizes stay fixed; only the gap along the strip flexes
    private void applyButtonSizing(boolean vertical) {
        int count = 0;
        for (ImageView button : menuButtons) {
            if (button.getVisibility() != View.GONE) count++;
        }
        count = Math.max(count, 1);
        Point screen = getScreenSize();
        int available = (vertical ? screen.y : screen.x) - dpToPx(8);
        int reserved = (tvTimer != null && tvTimer.getVisibility() != View.GONE)
                ? (vertical ? dpToPx(20) : dpToPx(50)) : 0;
        int chrome = dpToPx(8);

        int room = available - reserved - chrome;
        int size = Math.min(dpToPx(BUTTON_DP), room / count);
        size = Math.max(dpToPx(MIN_BUTTON_DP), size);

        int spare = room - size * count;
        int gap = Math.max(dpToPx(1), Math.min(spare / (count * 2), dpToPx(4)));
        int across = dpToPx(2);
        int padding = Math.max(0, (size - dpToPx(GLYPH_DP)) / 2);

        for (ImageView button : menuButtons) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) button.getLayoutParams();
            p.width = size;
            p.height = size;
            if (vertical) {
                p.setMargins(across, gap, across, gap);
            } else {
                p.setMargins(gap, across, gap, across);
            }
            button.setLayoutParams(p);
            button.setPadding(padding, padding, padding, padding);
        }
    }

    private void expand() {
        if (isExpanded) return;

        // Apply visibility first so sizing divides the strip across visible buttons
        int accent = getAccentColor();
        if (menuView != null) {
            menuView.setBackground(GlassStyleHelper.createOverlayGlassDrawable(context, 28f, accent, false));
        }
        if (tvTimer != null) {
            tvTimer.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 14f, accent, false));
        }
        for (ImageView button : menuButtons) {
            button.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 19f, accent, false));
        }
        applyRecordingVisibility();
        applyMenuOrientation();

        if (btnCamera != null) {
            boolean isCamActive = CameraOverlayController.isOverlayShowing() ||
                    (cameraController != null && cameraController.isShowing()) ||
                    settings.isCameraOverlayEnabled();
            btnCamera.setImageDrawable(new CameraIconDrawable(isCamActive, getAccentColor()));
        }

        // Measure dynamically since menu dimensions change with layout and visibility
        int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        menuView.measure(unspecified, unspecified);
        int menuWidth = menuView.getMeasuredWidth();
        int menuHeight = menuView.getMeasuredHeight();

        // Adjust coordinate so the expanded menu stays completely on screen
        params.x = clampX(params.x, menuWidth);
        params.y = clampY(params.y, menuHeight);
        
        isExpanded = true;
        
        // Animate bubbleView shrinking and fading out
        bubbleView.animate().cancel();
        menuView.animate().cancel();
        bubbleView.animate()
            .scaleX(0.5f)
            .scaleY(0.5f)
            .alpha(0f)
            .setDuration(120)
            .withEndAction(() -> {
                if (!isShowing || !isExpanded || bubbleView == null || menuView == null) return;
                bubbleView.setVisibility(View.GONE);
                menuView.setVisibility(View.VISIBLE);
                menuView.setScaleX(0.5f);
                menuView.setScaleY(0.5f);
                menuView.setAlpha(0f);
                menuView.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(150)
                    .start();
            })
            .start();

        try { windowManager.updateViewLayout(rootLayout, params); } catch (Exception ignored) {}

        // Start duration timer updates
        timerHandler.removeCallbacks(timerRunnable);
        timerHandler.post(timerRunnable);
    }

    public void collapse() {
        if (!isExpanded) return;

        dismissFacecamPopup();
        if (!isRecordingActive) {
            timerHandler.removeCallbacks(timerRunnable);
        }
        isExpanded = false;

        // Animate menuView shrinking and fading out
        bubbleView.animate().cancel();
        menuView.animate().cancel();
        menuView.animate()
            .scaleX(0.5f)
            .scaleY(0.5f)
            .alpha(0f)
            .setDuration(120)
            .withEndAction(() -> {
                if (!isShowing || isExpanded || bubbleView == null || menuView == null) return;
                menuView.setVisibility(View.GONE);
                bubbleView.setVisibility(View.VISIBLE);
                bubbleView.setScaleX(0.5f);
                bubbleView.setScaleY(0.5f);
                bubbleView.setAlpha(0f);
                bubbleView.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(getCollapsedBubbleAlpha())
                    .setDuration(150)
                    .start();
            })
            .start();

        try { windowManager.updateViewLayout(rootLayout, params); } catch (Exception ignored) {}
    }
    
    private void persistBubblePosition() {
        context.getSharedPreferences("floating_bubble_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt("bubble_x", params.x)
            .putInt("bubble_y", params.y)
            .putInt("bubble_gravity", params.gravity)
            .putBoolean("bubble_has_saved", true)
            .apply();
    }

    // Steals the gesture from buttons only past touch slop so taps still land
    private class DraggableMenu extends LinearLayout {
        private int startX;
        private int startY;
        private float downRawX;
        private float downRawY;
        private boolean dragging;

        DraggableMenu(Context context) {
            super(context);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downRawX = ev.getRawX();
                downRawY = ev.getRawY();
                dragging = false;
            } else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE && !dragging && movedPastSlop(ev)) {
                beginDrag(ev);
                return true;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = ev.getRawX();
                    downRawY = ev.getRawY();
                    dragging = false;
                    return true;

                case MotionEvent.ACTION_MOVE:
                    if (!dragging) {
                        if (!movedPastSlop(ev)) return true;
                        beginDrag(ev);
                    }
                    params.x = clampX(startX + (int) (ev.getRawX() - downRawX), menuWidth());
                    params.y = clampY(startY + (int) (ev.getRawY() - downRawY), menuHeight());
                    try { windowManager.updateViewLayout(rootLayout, params); } catch (Exception ignored) {}
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) persistBubblePosition();
                    dragging = false;
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        private int menuWidth() { return getWidth() > 0 ? getWidth() : bubbleSize; }

        private int menuHeight() { return getHeight() > 0 ? getHeight() : bubbleSize; }

        private boolean movedPastSlop(MotionEvent ev) {
            return Math.abs(ev.getRawX() - downRawX) > dpToPx(6)
                || Math.abs(ev.getRawY() - downRawY) > dpToPx(6);
        }

        // Re-anchor on drag start so normalising away END gravity cannot jump menu
        private void beginDrag(MotionEvent ev) {
            dragging = true;
            dismissFacecamPopup();
            if (params.gravity == (Gravity.TOP | Gravity.END)) {
                params.x = getScreenSize().x - params.x - menuWidth();
                params.gravity = Gravity.TOP | Gravity.START;
            }
            startX = params.x;
            startY = params.y;
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
        }
    }

    private void applyMenuOrientation() {
        if (menuView == null) return;

        // Setting means along the phone's long edge so it flips with device rotation
        boolean deviceLandscape = SettingsManager.isDeviceLandscape(context);
        boolean vertical = settings.isBubbleMenuVertical() ^ deviceLandscape;
        menuView.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        menuView.setGravity(Gravity.CENTER);

        // Shrink vertical timer margins so it fits inside a single-button column
        LinearLayout.LayoutParams timerParams = (LinearLayout.LayoutParams) tvTimer.getLayoutParams();
        timerParams.width = LinearLayout.LayoutParams.WRAP_CONTENT;
        timerParams.height = vertical ? LinearLayout.LayoutParams.WRAP_CONTENT : LinearLayout.LayoutParams.MATCH_PARENT;
        timerParams.gravity = Gravity.CENTER;
        int side = vertical ? 0 : dpToPx(8);
        timerParams.setMargins(side, vertical ? dpToPx(2) : 0, side, vertical ? dpToPx(2) : 0);
        tvTimer.setLayoutParams(timerParams);
        tvTimer.setTextSize(11f);
        applyButtonSizing(vertical);
    }

    public void setRecordingState(boolean recording) {
        onRecordingStateChanged(recording);
    }

    public void onRecordingStateChanged(boolean recording) {
        isRecordingActive = recording;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            applyRecordingVisibility();
            if (isExpanded) {
                applyMenuOrientation();
                if (rootLayout != null && rootLayout.isAttachedToWindow()) {
                    try { windowManager.updateViewLayout(rootLayout, params); } catch (Exception ignored) {}
                }
            }
        });
    }

    private float getCollapsedBubbleAlpha() {
        if (isRecordingActive && settings.getBubbleRecordingMode() == SettingsManager.BUBBLE_REC_INVISIBLE_TAP) {
            return 0f;
        }
        return 1f;
    }

    // Show transport controls only while recording and optional gear per setting
    private void applyRecordingVisibility() {
        if (bubbleView != null && !isExpanded) {
            bubbleView.setAlpha(getCollapsedBubbleAlpha());
        }
        if (tvBubbleTimer != null) {
            tvBubbleTimer.setVisibility(isRecordingActive ? View.VISIBLE : View.GONE);
            if (!isRecordingActive) {
                tvBubbleTimer.setText("00:00");
            }
        }
        if (isShowing) {
            timerHandler.removeCallbacks(timerRunnable);
            if (isRecordingActive || isExpanded) {
                timerHandler.post(timerRunnable);
            }
        }
        if (menuView == null) return;
        if (btnRecordStop != null) {
            btnRecordStop.setImageDrawable(isRecordingActive ? new StopIconDrawable() : new RecordIconDrawable());
        }
        if (btnPause != null) {
            btnPause.setVisibility(isRecordingActive ? View.VISIBLE : View.GONE);
            btnPause.setImageDrawable(new PauseIconDrawable(service.isPaused()));
        }
        if (btnScreenshot != null) btnScreenshot.setVisibility(View.VISIBLE);
        if (btnGear != null) {
            btnGear.setVisibility(settings.isBubbleGearEnabled() ? View.VISIBLE : View.GONE);
        }
        if (tvTimer != null) tvTimer.setVisibility(isRecordingActive ? View.VISIBLE : View.GONE);
        if (btnMic != null) {
            boolean showMic = isRecordingActive && service.isAudioSourceSystem();
            btnMic.setVisibility(showMic ? View.VISIBLE : View.GONE);
            btnMic.setImageDrawable(new MicIconDrawable(service.isMicMuted()));
        }
    }

    // Re-fit overlay coordinates after display rotation so windows stay on screen
    public void onConfigurationChanged() {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (!isShowing || rootLayout == null) return;

            if (isExpanded) collapse();

            params.x = clampX(params.x, bubbleSize);
            params.y = clampY(params.y, bubbleSize);
            try {
                windowManager.updateViewLayout(rootLayout, params);
            } catch (Exception ignored) {}

            if (dismissTargetView != null) {
                hideDismissTarget();
                showDismissTarget();
            }

            if (brushController != null) {
                brushController.onConfigurationChanged();
            }
        });
    }

    private void showDismissTarget() {
        if (dismissTargetView != null) return;

        WindowManager.LayoutParams dismissParams = new WindowManager.LayoutParams(
            dismissSize,
            dismissSize,
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        );

        // Bottom centre follows display rotation automatically
        dismissParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        dismissParams.y = dismissOffset();

        ImageView target = new ImageView(context);
        target.setImageDrawable(new DismissTargetDrawable());
        try {
            windowManager.addView(target, dismissParams);
            dismissTargetView = target;
        } catch (Exception e) {
            android.util.Log.e("FloatingController", "Dismiss target rejected by the system", e);
        }
    }

    private void hideDismissTarget() {
        if (dismissTargetView == null) return;
        try { windowManager.removeView(dismissTargetView); } catch (Exception ignored) {}
        dismissTargetView = null;
    }

    // Keep dismiss target at the same screen fraction, clear of the gesture bar
    private int dismissOffset() {
        return Math.max(dpToPx(24), (int) (getScreenSize().y * 0.11f) - dismissSize / 2);
    }

    private boolean isOverDismissTarget(float rawX, float rawY) {
        if (dismissTargetView == null) return false;
        Point screen = getScreenSize();
        float cx = screen.x / 2f;
        float cy = screen.y - dismissOffset() - dismissSize / 2f;
        return Math.hypot(rawX - cx, rawY - cy) < dismissSize;
    }

    public void dismissBrushQuietly() {
        if (brushController != null) {
            brushController.dismissQuietly();
            brushController = null;
        }
        if (!isDismissed && bubbleView != null && !isExpanded) {
            bubbleView.setVisibility(View.VISIBLE);
            bubbleView.setScaleX(1f);
            bubbleView.setScaleY(1f);
            bubbleView.setAlpha(getCollapsedBubbleAlpha());
        }
    }

    public void dismiss() {
        isDismissed = true;
        dismissFacecamPopup();
        hideDismissTarget();
        timerHandler.removeCallbacks(timerRunnable);
        if (bubbleView != null) bubbleView.animate().cancel();
        if (menuView != null) menuView.animate().cancel();
        dismissBrushQuietly();
        if (cameraController != null) {
            cameraController.dismiss();
            cameraController = null;
        }
        if (rootLayout != null) {
            try {
                if (rootLayout.isAttachedToWindow()) {
                    windowManager.removeViewImmediate(rootLayout);
                }
            } catch (Exception ignored) {}
            rootLayout = null;
            isShowing = false;
            isExpanded = false;
        }
    }

    public void hide() {
        isHidden = true;
        hideTemporarilyForOverlay();
    }

    private void hideTemporarilyForOverlay() {
        dismissFacecamPopup();
        timerHandler.removeCallbacks(timerRunnable);
        if (rootLayout != null) {
            rootLayout.setVisibility(View.GONE);
        }
    }

    public void refreshTheme() {
        timerHandler.post(() -> {
            if (isDismissed) return;
            int accent = getAccentColor();
            if (menuView != null) {
                menuView.setBackground(GlassStyleHelper.createOverlayGlassDrawable(context, 28f, accent, false));
            }
            if (tvTimer != null) {
                tvTimer.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 14f, accent, false));
            }
            for (ImageView button : menuButtons) {
                button.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 19f, accent, false));
            }
            if (brushController != null) {
                brushController.refreshTheme();
            }
        });
    }

    public void updatePauseState(boolean isPaused) {
        if (btnPause != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                btnPause.setImageDrawable(new PauseIconDrawable(isPaused));
            });
        }
    }

    public void updateMicState() {
        if (btnMic != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                btnMic.setImageDrawable(new MicIconDrawable(service.isMicMuted()));
            });
        }
    }

    public void updateCameraState() {
        if (btnCamera != null) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                boolean isCamActive = CameraOverlayController.isOverlayShowing() ||
                        (cameraController != null && cameraController.isShowing()) ||
                        new SettingsManager(context).isCameraOverlayEnabled();
                btnCamera.setImageDrawable(new CameraIconDrawable(isCamActive, getAccentColor()));
            });
        }
    }
    
    private Point getScreenSize() {
        return SettingsManager.getDisplaySize(context);
    }
    
    private int clampX(int x, int viewWidth) {
        Point size = getScreenSize();
        int maxX = size.x - viewWidth;
        return Math.max(0, Math.min(x, maxX));
    }
    
    private int clampY(int y, int viewHeight) {
        Point size = getScreenSize();
        int maxY = size.y - viewHeight;
        return Math.max(0, Math.min(y, maxY));
    }
    
    private int dpToPx(float dp) {
        return (int) (dp * context.getResources().getDisplayMetrics().density);
    }

    // --- Custom Drawables ---

    private static class HexagonDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            
            float radius = Math.min(w, h) / 2f - 4f;
            float cx = w / 2f;
            float cy = h / 2f;
            
            path.reset();
            for (int i = 0; i < 6; i++) {
                double angle = Math.toRadians(90 + i * 60);
                float x = (float) (cx + radius * Math.cos(angle));
                float y = (float) (cy + radius * Math.sin(angle));
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            path.close();
            
            // Draw transparent glass fill
            paint.setColor(Color.parseColor("#4DFFFFFF")); // 30% transparent white
            paint.setStyle(Paint.Style.FILL);
            canvas.drawPath(path, paint);
            
            // Draw sharp frosted white stroke
            paint.setColor(Color.parseColor("#B3FFFFFF")); // 70% transparent white border
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(4f);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class PauseIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean isPlay;

        public PauseIconDrawable(boolean isPlay) {
            this.isPlay = isPlay;
            paint.setColor(Color.WHITE);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            
            if (isPlay) {
                Path path = new Path();
                path.moveTo(w * 0.35f, h * 0.25f);
                path.lineTo(w * 0.75f, h * 0.5f);
                path.lineTo(w * 0.35f, h * 0.75f);
                path.close();
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRect(w * 0.3f, h * 0.25f, w * 0.42f, h * 0.75f, paint);
                canvas.drawRect(w * 0.58f, h * 0.25f, w * 0.7f, h * 0.75f, paint);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class StopIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public StopIconDrawable() {
            paint.setColor(Color.WHITE);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRect(w * 0.3f, h * 0.3f, w * 0.7f, h * 0.7f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class CloseIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public CloseIconDrawable() {
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(5f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            canvas.drawLine(w * 0.35f, h * 0.35f, w * 0.65f, h * 0.65f, paint);
            canvas.drawLine(w * 0.65f, h * 0.35f, w * 0.35f, h * 0.65f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class ScreenshotIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public ScreenshotIconDrawable() {
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(4.5f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            
            float left = w * 0.25f;
            float right = w * 0.75f;
            float top = h * 0.25f;
            float bottom = h * 0.75f;
            float length = w * 0.15f; // length of each bracket arm
            
            // Top-Left corner
            canvas.drawLine(left, top, left + length, top, paint);
            canvas.drawLine(left, top, left, top + length, paint);
            
            // Top-Right corner
            canvas.drawLine(right, top, right - length, top, paint);
            canvas.drawLine(right, top, right, top + length, paint);
            
            // Bottom-Left corner
            canvas.drawLine(left, bottom, left + length, bottom, paint);
            canvas.drawLine(left, bottom, left, bottom - length, paint);
            
            // Bottom-Right corner
            canvas.drawLine(right, bottom, right - length, bottom, paint);
            canvas.drawLine(right, bottom, right, bottom - length, paint);
            
            // Central dot (fill)
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.08f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class MicIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean isMuted;

        public MicIconDrawable(boolean isMuted) {
            this.isMuted = isMuted;
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            
            paint.setStyle(Paint.Style.FILL);
            if (!isMuted) {
                paint.setColor(Color.RED);
            } else {
                paint.setColor(Color.WHITE);
            }
            
            // 1. Microphone body (rounded rect)
            float left = w * 0.38f;
            float right = w * 0.62f;
            float top = h * 0.25f;
            float bottom = h * 0.58f;
            canvas.drawRoundRect(left, top, right, bottom, 10f, 10f, paint);
            
            // 2. Microphone U-stand (stroke)
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(4f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            
            float uLeft = w * 0.3f;
            float uRight = w * 0.7f;
            float uTop = h * 0.42f;
            float uBottom = h * 0.64f;
            
            android.graphics.RectF oval = new android.graphics.RectF(uLeft, uTop, uRight, uBottom);
            canvas.drawArc(oval, 0, 180, false, paint);
            
            // 3. Stand stem & base plate
            canvas.drawLine(w * 0.5f, uBottom, w * 0.5f, h * 0.78f, paint);
            canvas.drawLine(w * 0.38f, h * 0.78f, w * 0.62f, h * 0.78f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private int getAccentColor() {
        return GlassStyleHelper.getActiveAccentColor(context);
    }

    private void showFacecamPopup() {
        dismissFacecamPopup();

        if (cameraController == null) {
            cameraController = CameraOverlayController.getInstance(context);
        }

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER);

        layout.setBackground(GlassStyleHelper.createOverlayGlassDrawable(context, 24f, getAccentColor(), false));
        layout.setPadding(dpToPx(8), dpToPx(4), dpToPx(8), dpToPx(4));

        String frontStr = context.getString(R.string.camera_front);
        String backStr = context.getString(R.string.camera_back);
        TextView btnFlip = createPopupTextButton(cameraController.isFrontCamera() ? frontStr : backStr, v -> {
            cameraController.switchCamera();
            ((TextView) v).setText(cameraController.isFrontCamera() ? frontStr : backStr);
            android.widget.Toast.makeText(context, cameraController.isFrontCamera() ? R.string.toast_front_camera : R.string.toast_back_camera, android.widget.Toast.LENGTH_SHORT).show();
        });

        TextView btnShape = createPopupTextButton(getCameraShapeLabel(cameraController.getCurrentShape()), v -> {
            int nextShape = (cameraController.getCurrentShape() + 1) % 5;
            cameraController.setShape(nextShape);
            ((TextView) v).setText(getCameraShapeLabel(nextShape));
        });

        String smallStr = context.getString(R.string.camera_size_small);
        String medStr = context.getString(R.string.camera_size_medium);
        String largeStr = context.getString(R.string.camera_size_large);
        String sizeLabel = cameraController.getCurrentSizeDp() == CameraOverlayController.SIZE_SMALL ? smallStr
                : (cameraController.getCurrentSizeDp() == CameraOverlayController.SIZE_MEDIUM ? medStr : largeStr);
        TextView btnSize = createPopupTextButton(sizeLabel, v -> {
            int nextSize = (cameraController.getCurrentSizeDp() == CameraOverlayController.SIZE_SMALL) ? CameraOverlayController.SIZE_MEDIUM
                    : ((cameraController.getCurrentSizeDp() == CameraOverlayController.SIZE_MEDIUM) ? CameraOverlayController.SIZE_LARGE : CameraOverlayController.SIZE_SMALL);
            cameraController.setSize(nextSize);
            String label = nextSize == CameraOverlayController.SIZE_SMALL ? smallStr : (nextSize == CameraOverlayController.SIZE_MEDIUM ? medStr : largeStr);
            ((TextView) v).setText(label);
        });

        String lockedStr = context.getString(R.string.camera_pos_locked);
        String moveStr = context.getString(R.string.camera_pos_move);
        TextView btnLock = createPopupTextButton(cameraController.isPositionLocked() ? lockedStr : moveStr, v -> {
            boolean nextLocked = !cameraController.isPositionLocked();
            cameraController.setPositionLocked(nextLocked);
            ((TextView) v).setText(nextLocked ? lockedStr : moveStr);
            android.widget.Toast.makeText(context, nextLocked ? R.string.toast_facecam_locked : R.string.toast_facecam_movable, android.widget.Toast.LENGTH_SHORT).show();
        });

        ImageView btnClosePopup = new ImageView(context);
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dpToPx(36), dpToPx(36));
        closeParams.setMargins(dpToPx(2), dpToPx(2), dpToPx(2), dpToPx(2));
        btnClosePopup.setLayoutParams(closeParams);
        btnClosePopup.setPadding(dpToPx(6), dpToPx(6), dpToPx(6), dpToPx(6));
        btnClosePopup.setImageDrawable(new CloseIconDrawable());
        btnClosePopup.setOnClickListener(v -> dismissFacecamPopup());

        layout.addView(btnFlip);
        layout.addView(btnShape);
        layout.addView(btnSize);
        layout.addView(btnLock);
        layout.addView(btnClosePopup);

        int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        WindowManager.LayoutParams popupParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
        );

        layout.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        );
        int popupWidth = layout.getMeasuredWidth();
        int popupHeight = layout.getMeasuredHeight();

        int menuWidth = (menuView != null && menuView.getWidth() > 0)
                ? menuView.getWidth()
                : (service.isAudioSourceSystem() ? dpToPx(352) : dpToPx(304));
        int menuHeight = (menuView != null && menuView.getHeight() > 0)
                ? menuView.getHeight()
                : dpToPx(56);

        Point screenSize = getScreenSize();
        int menuLeftX = (params.gravity == (Gravity.TOP | Gravity.END))
                ? (screenSize.x - params.x - menuWidth) : params.x;
        int menuCenterX = menuLeftX + (menuWidth / 2);
        int popupX = menuCenterX - (popupWidth / 2);

        // Position popup DOWN below the floating menu
        int popupY = params.y + menuHeight + dpToPx(8);
        if (popupY + popupHeight > screenSize.y && params.y - popupHeight - dpToPx(8) >= 0) {
            popupY = params.y - popupHeight - dpToPx(8);
        }

        popupParams.gravity = Gravity.TOP | Gravity.START;
        popupParams.x = clampX(popupX, popupWidth);
        popupParams.y = clampY(popupY, popupHeight);

        layout.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                dismissFacecamPopup();
                return true;
            }
            return false;
        });

        cameraPopupView = layout;
        try {
            windowManager.addView(cameraPopupView, popupParams);
        } catch (Exception e) {
            android.util.Log.e("FloatingController", "Failed to show camera popup", e);
        }
    }

    private void dismissFacecamPopup() {
        if (cameraPopupView != null) {
            try {
                if (cameraPopupView.isAttachedToWindow()) {
                    windowManager.removeViewImmediate(cameraPopupView);
                }
            } catch (Exception ignored) {}
            cameraPopupView = null;
        }
    }

    private String getCameraShapeLabel(int shape) {
        switch (shape) {
            case CameraOverlayController.SHAPE_ROUNDED_RECT:
                return context.getString(R.string.camera_shape_rect);
            case CameraOverlayController.SHAPE_SQUARE:
                return context.getString(R.string.camera_shape_square);
            case CameraOverlayController.SHAPE_PORTRAIT:
                return context.getString(R.string.camera_shape_portrait);
            case CameraOverlayController.SHAPE_LANDSCAPE:
                return context.getString(R.string.camera_shape_landscape);
            default:
                return context.getString(R.string.camera_shape_circle);
        }
    }

    private TextView createPopupTextButton(String text, View.OnClickListener listener) {
        TextView tv = new TextView(context);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dpToPx(36)
        );
        lp.setMargins(dpToPx(3), dpToPx(2), dpToPx(3), dpToPx(2));
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(12f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dpToPx(8), 0, dpToPx(8), 0);

        tv.setBackground(GlassStyleHelper.createOverlayPillDrawable(context, 14f, getAccentColor(), false));

        tv.setOnClickListener(listener);
        return tv;
    }

    private static class CameraIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean isActive;
        private final int accentColor;

        public CameraIconDrawable(boolean isActive, int accentColor) {
            this.isActive = isActive;
            this.accentColor = accentColor;
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) return;

            paint.setColor(isActive ? accentColor : Color.WHITE);

            // Camera top viewfinder bump
            float bumpLeft = w * 0.38f;
            float bumpTop = h * 0.22f;
            float bumpRight = w * 0.62f;
            float bumpBottom = h * 0.32f;
            RectF bumpRect = new RectF(bumpLeft, bumpTop, bumpRight, bumpBottom);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(bumpRect, 4f, 4f, paint);

            // Camera main body
            float bodyLeft = w * 0.18f;
            float bodyTop = h * 0.30f;
            float bodyRight = w * 0.82f;
            float bodyBottom = h * 0.78f;
            RectF bodyRect = new RectF(bodyLeft, bodyTop, bodyRight, bodyBottom);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3.5f);
            canvas.drawRoundRect(bodyRect, 8f, 8f, paint);

            // Lens circle
            paint.setStyle(isActive ? Paint.Style.FILL : Paint.Style.STROKE);
            paint.setStrokeWidth(3f);
            canvas.drawCircle(w * 0.5f, h * 0.54f, w * 0.16f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class RecordIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public RecordIconDrawable() {
            paint.setColor(Color.parseColor("#EF4444"));
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            canvas.drawCircle(w * 0.5f, h * 0.5f, Math.min(w, h) * 0.28f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class GearIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public GearIconDrawable() {
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(4f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float size = Math.min(w, h);
            float radius = size * 0.22f;

            canvas.drawCircle(cx, cy, radius, paint);

            for (int i = 0; i < 8; i++) {
                double angle = Math.toRadians(i * 45);
                float cos = (float) Math.cos(angle);
                float sin = (float) Math.sin(angle);
                canvas.drawLine(
                    cx + cos * radius, cy + sin * radius,
                    cx + cos * (radius + size * 0.13f), cy + sin * (radius + size * 0.13f),
                    paint
                );
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class RotateIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean isVertical;

        public RotateIconDrawable(boolean isVertical) {
            this.isVertical = isVertical;
            paint.setColor(Color.WHITE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float size = Math.min(w, h);
            float cx = w * 0.5f;
            float cy = h * 0.5f;

            // Inner slab stays oriented to show which way the menu will sit
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(size * 0.085f);
            float shortHalf = size * 0.12f;
            float longHalf = size * 0.19f;
            android.graphics.RectF body = isVertical
                ? new android.graphics.RectF(cx - shortHalf, cy - longHalf, cx + shortHalf, cy + longHalf)
                : new android.graphics.RectF(cx - longHalf, cy - shortHalf, cx + longHalf, cy + shortHalf);
            canvas.drawRoundRect(body, size * 0.05f, size * 0.05f, paint);

            float r = size * 0.37f;
            android.graphics.RectF oval = new android.graphics.RectF(cx - r, cy - r, cx + r, cy + r);
            paint.setStrokeWidth(size * 0.075f);
            canvas.drawArc(oval, 150, 110, false, paint);
            canvas.drawArc(oval, -30, 110, false, paint);

            paint.setStyle(Paint.Style.FILL);
            arrowHead(canvas, cx, cy - r, 1f, 0f, size * 0.13f);
            arrowHead(canvas, cx, cy + r, -1f, 0f, size * 0.13f);
        }

        private void arrowHead(Canvas canvas, float x, float y, float dx, float dy, float s) {
            Path p = new Path();
            p.moveTo(x + dx * s, y + dy * s);
            p.lineTo(x - dy * s * 0.75f, y + dx * s * 0.75f);
            p.lineTo(x + dy * s * 0.75f, y - dx * s * 0.75f);
            p.close();
            canvas.drawPath(p, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static class DismissTargetDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override
        public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            float radius = Math.min(w, h) * 0.5f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.parseColor("#CCEF4444"));
            canvas.drawCircle(w * 0.5f, h * 0.5f, radius, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(radius * 0.16f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(w * 0.36f, h * 0.36f, w * 0.64f, h * 0.64f, paint);
            canvas.drawLine(w * 0.64f, h * 0.36f, w * 0.36f, h * 0.64f, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
