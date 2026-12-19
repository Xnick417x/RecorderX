package com.zygisk_enc.RecorderX;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public class CropAreaOverlayController {
    private static final String TAG = "RecorderX_CropOverlay";
    private static CropAreaOverlayController sInstance;

    public static synchronized CropAreaOverlayController getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new CropAreaOverlayController(context.getApplicationContext());
        }
        return sInstance;
    }

    public static synchronized boolean isAnyOverlayShowing() {
        return sInstance != null && (sInstance.selectorRoot != null || sInstance.liveFrameView != null);
    }

    private final Context context;
    private final WindowManager windowManager;
    private final SettingsManager settings;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object rectLock = new Object();
    private final RectF liveNormalizedRect;

    public interface LiveCropListener {
        void onCropChanged(RectF normalizedRect);
    }

    private FrameLayout selectorRoot;
    private View liveFrameView;
    private TextView liveHandleView;
    private WindowManager.LayoutParams liveHandleParams;
    private boolean liveLocked = false;
    private volatile LiveCropListener liveCropListener;

    public void setLiveCropListener(LiveCropListener listener) {
        this.liveCropListener = listener;
    }

    private CropAreaOverlayController(Context context) {
        this.context = context;
        this.windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        this.settings = new SettingsManager(context);
        this.liveNormalizedRect = settings.getCropAreaNormalized();
    }

    public Rect getLiveCropRect(int sourceWidth, int sourceHeight) {
        RectF norm;
        synchronized (rectLock) {
            norm = new RectF(liveNormalizedRect);
        }
        int left = Math.round(norm.left * sourceWidth);
        int top = Math.round(norm.top * sourceHeight);
        int right = Math.round(norm.right * sourceWidth);
        int bottom = Math.round(norm.bottom * sourceHeight);
        return new Rect(left, top, right, bottom);
    }

    public void reloadFromSettings() {
        synchronized (rectLock) {
            liveNormalizedRect.set(settings.getCropAreaNormalized());
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    public void showSelector(Runnable onSaved) {
        mainHandler.post(() -> {
            dismissAllInternal();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    && !android.provider.Settings.canDrawOverlays(context)) {
                return;
            }
            reloadFromSettings();

            int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lp.setFitInsetsTypes(0);
            }

            Point screen = SettingsManager.getDisplaySize(context);
            int accent = GlassStyleHelper.getActiveAccentColor(context);
            selectorRoot = new FrameLayout(context);

            SelectorCanvasView canvasView = new SelectorCanvasView(context, screen.x, screen.y, accent);
            selectorRoot.addView(canvasView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            boolean isFrost = GlassStyleHelper.isFrostFlavor(context);
            LinearLayout bar = new LinearLayout(context);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER);
            bar.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10));
            bar.setBackground(GlassStyleHelper.createThemedOverlayDrawable(
                    context, isFrost ? 22f : 10f, accent));

            TextView btnCancel = makeBarButton(
                    context.getString(R.string.btn_cancel),
                    Color.WHITE,
                    Color.TRANSPARENT,
                    isFrost ? 0 : accent,
                    isFrost ? 14f : 4f);
            btnCancel.setOnClickListener(v -> dismissAllInternal());

            TextView btnSave = makeBarButton(
                    context.getString(R.string.crop_btn_save),
                    Color.BLACK,
                    accent,
                    0,
                    isFrost ? 14f : 4f);
            btnSave.setOnClickListener(v -> {
                RectF chosen = canvasView.getNormalizedRect();
                synchronized (rectLock) {
                    liveNormalizedRect.set(chosen);
                }
                settings.setCropAreaNormalized(chosen);
                dismissAllInternal();
                if (onSaved != null) {
                    onSaved.run();
                }
            });

            bar.addView(btnCancel);
            bar.addView(btnSave);

            FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            barLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            barLp.bottomMargin = dpToPx(72);
            selectorRoot.addView(bar, barLp);

            try {
                windowManager.addView(selectorRoot, lp);
            } catch (Exception e) {
                Log.e(TAG, "Failed showing crop area selector", e);
                selectorRoot = null;
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    public void showLiveFrame() {
        mainHandler.post(() -> {
            dismissAllInternal();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    && !android.provider.Settings.canDrawOverlays(context)) {
                return;
            }
            reloadFromSettings();
            liveLocked = false;

            int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            int accent = GlassStyleHelper.getActiveAccentColor(context);

            // Touch-passthrough dashed frame around live capture region
            WindowManager.LayoutParams frameLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                frameLp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                frameLp.setFitInsetsTypes(0);
            }
            LiveFrameView frame = new LiveFrameView(context, accent);
            liveFrameView = frame;

            // External drag handle sits outside the top edge so it stays out of captured video
            liveHandleParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
            );
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                liveHandleParams.setFitInsetsTypes(0);
            }
            liveHandleParams.gravity = Gravity.TOP | Gravity.START;

            liveHandleView = new TextView(context);
            liveHandleView.setText(R.string.crop_live_handle);
            liveHandleView.setTextColor(Color.WHITE);
            liveHandleView.setTextSize(10f);
            liveHandleView.setTypeface(Typeface.DEFAULT_BOLD);
            liveHandleView.setPadding(dpToPx(10), dpToPx(4), dpToPx(10), dpToPx(4));
            float handleRadius = GlassStyleHelper.isFrostFlavor(context) ? 12f : 6f;
            liveHandleView.setBackground(GlassStyleHelper.createThemedOverlayDrawable(context, handleRadius, accent));

            positionHandleOutsideCrop();

            liveHandleView.setOnTouchListener(new View.OnTouchListener() {
                private float startRawX, startRawY;
                private float startLeft, startTop, widthNorm, heightNorm;
                private boolean moved;

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    Point screen = SettingsManager.getDisplaySize(context);
                    if (screen.x <= 0 || screen.y <= 0) return false;
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            startRawX = event.getRawX();
                            startRawY = event.getRawY();
                            moved = false;
                            synchronized (rectLock) {
                                startLeft = liveNormalizedRect.left;
                                startTop = liveNormalizedRect.top;
                                widthNorm = liveNormalizedRect.width();
                                heightNorm = liveNormalizedRect.height();
                            }
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            if (liveLocked) return true;
                            float dx = (event.getRawX() - startRawX) / screen.x;
                            float dy = (event.getRawY() - startRawY) / screen.y;
                            if (Math.abs(event.getRawX() - startRawX) > dpToPx(4)
                                    || Math.abs(event.getRawY() - startRawY) > dpToPx(4)) {
                                moved = true;
                            }
                            float newLeft = Math.max(0f, Math.min(1f - widthNorm, startLeft + dx));
                            float newTop = Math.max(0f, Math.min(1f - heightNorm, startTop + dy));
                            RectF updated;
                            synchronized (rectLock) {
                                liveNormalizedRect.set(newLeft, newTop, newLeft + widthNorm, newTop + heightNorm);
                                updated = new RectF(liveNormalizedRect);
                            }
                            LiveCropListener listener = liveCropListener;
                            if (listener != null) {
                                listener.onCropChanged(updated);
                            }
                            if (liveFrameView != null) {
                                liveFrameView.invalidate();
                            }
                            positionHandleOutsideCrop();
                            try { windowManager.updateViewLayout(liveHandleView, liveHandleParams); } catch (Exception ignored) {}
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (!moved) {
                                liveLocked = !liveLocked;
                                liveHandleView.setText(liveLocked
                                        ? R.string.crop_live_handle_locked
                                        : R.string.crop_live_handle);
                            } else {
                                RectF copy;
                                synchronized (rectLock) { copy = new RectF(liveNormalizedRect); }
                                settings.setCropAreaNormalized(copy);
                            }
                            return true;
                    }
                    return false;
                }
            });

            try {
                windowManager.addView(liveFrameView, frameLp);
                windowManager.addView(liveHandleView, liveHandleParams);
            } catch (Exception e) {
                Log.e(TAG, "Failed adding live crop frame overlay", e);
                dismissAllInternal();
            }
        });
    }

    public void dismiss() {
        mainHandler.post(this::dismissAllInternal);
    }

    private void positionHandleOutsideCrop() {
        if (liveHandleParams == null) return;
        Point screen = SettingsManager.getDisplaySize(context);
        RectF r;
        synchronized (rectLock) { r = new RectF(liveNormalizedRect); }
        int cropLeft = Math.round(r.left * screen.x);
        int cropTop = Math.round(r.top * screen.y);
        int cropBottom = Math.round(r.bottom * screen.y);
        int handleH = dpToPx(28);
        liveHandleParams.x = Math.max(dpToPx(8), Math.min(cropLeft, Math.max(0, screen.x - dpToPx(120))));
        if (cropTop >= handleH + dpToPx(6)) {
            liveHandleParams.y = cropTop - handleH - dpToPx(4);
        } else if (cropBottom + handleH + dpToPx(6) <= screen.y) {
            liveHandleParams.y = cropBottom + dpToPx(4);
        } else {
            liveHandleParams.y = dpToPx(8);
        }
    }

    private void dismissAllInternal() {
        if (selectorRoot != null) {
            try {
                if (selectorRoot.isAttachedToWindow()) {
                    windowManager.removeViewImmediate(selectorRoot);
                }
            } catch (Exception ignored) {}
            selectorRoot = null;
        }
        if (liveFrameView != null) {
            try {
                if (liveFrameView.isAttachedToWindow()) {
                    windowManager.removeViewImmediate(liveFrameView);
                }
            } catch (Exception ignored) {}
            liveFrameView = null;
        }
        if (liveHandleView != null) {
            try {
                if (liveHandleView.isAttachedToWindow()) {
                    windowManager.removeViewImmediate(liveHandleView);
                }
            } catch (Exception ignored) {}
            liveHandleView = null;
        }
    }

    private TextView makeBarButton(String text, int textColor, int bgColor, int strokeColor, float radiusDp) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dpToPx(16), dpToPx(9), dpToPx(16), dpToPx(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dpToPx(radiusDp));
        bg.setColor(bgColor);
        if (strokeColor != 0) {
            bg.setStroke(Math.max(1, dpToPx(1f)), strokeColor);
        }
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dpToPx(5), 0, dpToPx(5), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private int dpToPx(float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private final class LiveFrameView extends View {
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LiveFrameView(Context ctx, int accent) {
            super(ctx);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(accent);
            strokePaint.setStrokeWidth(dpToPx(2));
            strokePaint.setPathEffect(new DashPathEffect(new float[]{dpToPx(8), dpToPx(6)}, 0));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            RectF norm;
            synchronized (rectLock) { norm = new RectF(liveNormalizedRect); }
            int w = getWidth();
            int h = getHeight();
            float outset = dpToPx(3);
            float l = norm.left * w - outset;
            float t = norm.top * h - outset;
            float r = norm.right * w + outset;
            float b = norm.bottom * h + outset;
            canvas.drawRect(l, t, r, b, strokePaint);
        }
    }

    private final class SelectorCanvasView extends View {
        private static final int MODE_NONE = 0;
        private static final int MODE_MOVE = 1;
        private static final int MODE_TL = 2;
        private static final int MODE_TR = 3;
        private static final int MODE_BL = 4;
        private static final int MODE_BR = 5;

        private final Paint scrimPaint = new Paint();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box;
        private final int screenW;
        private final int screenH;
        private final float minBoxPx;
        private final float cornerSlop;
        private int dragMode = MODE_NONE;
        private float lastX, lastY;

        SelectorCanvasView(Context ctx, int screenW, int screenH, int accent) {
            super(ctx);
            this.screenW = Math.max(1, screenW);
            this.screenH = Math.max(1, screenH);
            this.minBoxPx = dpToPx(96);
            this.cornerSlop = dpToPx(32);

            RectF norm;
            synchronized (rectLock) { norm = new RectF(liveNormalizedRect); }
            this.box = new RectF(
                    norm.left * this.screenW,
                    norm.top * this.screenH,
                    norm.right * this.screenW,
                    norm.bottom * this.screenH);

            scrimPaint.setColor(Color.argb(145, 0, 0, 0));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setColor(accent);
            borderPaint.setStrokeWidth(dpToPx(2.5f));
            handlePaint.setStyle(Paint.Style.FILL);
            handlePaint.setColor(accent);
            textPaint.setColor(Color.WHITE);
            textPaint.setTypeface(Typeface.MONOSPACE);
            textPaint.setTextSize(dpToPx(12));
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        RectF getNormalizedRect() {
            int w = Math.max(1, getWidth() > 0 ? getWidth() : screenW);
            int h = Math.max(1, getHeight() > 0 ? getHeight() : screenH);
            return new RectF(
                    Math.max(0f, Math.min(1f, box.left / w)),
                    Math.max(0f, Math.min(1f, box.top / h)),
                    Math.max(0f, Math.min(1f, box.right / w)),
                    Math.max(0f, Math.min(1f, box.bottom / h)));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            canvas.drawRect(0, 0, w, box.top, scrimPaint);
            canvas.drawRect(0, box.bottom, w, h, scrimPaint);
            canvas.drawRect(0, box.top, box.left, box.bottom, scrimPaint);
            canvas.drawRect(box.right, box.top, w, box.bottom, scrimPaint);

            canvas.drawRect(box, borderPaint);
            float hr = dpToPx(8);
            canvas.drawCircle(box.left, box.top, hr, handlePaint);
            canvas.drawCircle(box.right, box.top, hr, handlePaint);
            canvas.drawCircle(box.left, box.bottom, hr, handlePaint);
            canvas.drawCircle(box.right, box.bottom, hr, handlePaint);

            int cw = Math.round(box.width());
            int ch = Math.round(box.height());
            String label = cw + " × " + ch;
            canvas.drawText(label, box.centerX(), Math.max(dpToPx(28), box.top - dpToPx(12)), textPaint);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            int w = Math.max(1, getWidth());
            int h = Math.max(1, getHeight());
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = x;
                    lastY = y;
                    if (near(x, y, box.left, box.top)) dragMode = MODE_TL;
                    else if (near(x, y, box.right, box.top)) dragMode = MODE_TR;
                    else if (near(x, y, box.left, box.bottom)) dragMode = MODE_BL;
                    else if (near(x, y, box.right, box.bottom)) dragMode = MODE_BR;
                    else if (box.contains(x, y)) dragMode = MODE_MOVE;
                    else dragMode = MODE_NONE;
                    return dragMode != MODE_NONE;
                case MotionEvent.ACTION_MOVE:
                    float dx = x - lastX;
                    float dy = y - lastY;
                    lastX = x;
                    lastY = y;
                    if (dragMode == MODE_MOVE) {
                        float bw = box.width();
                        float bh = box.height();
                        float nl = Math.max(0, Math.min(w - bw, box.left + dx));
                        float nt = Math.max(0, Math.min(h - bh, box.top + dy));
                        box.set(nl, nt, nl + bw, nt + bh);
                    } else if (dragMode == MODE_TL) {
                        box.left = Math.max(0, Math.min(box.right - minBoxPx, box.left + dx));
                        box.top = Math.max(0, Math.min(box.bottom - minBoxPx, box.top + dy));
                    } else if (dragMode == MODE_TR) {
                        box.right = Math.min(w, Math.max(box.left + minBoxPx, box.right + dx));
                        box.top = Math.max(0, Math.min(box.bottom - minBoxPx, box.top + dy));
                    } else if (dragMode == MODE_BL) {
                        box.left = Math.max(0, Math.min(box.right - minBoxPx, box.left + dx));
                        box.bottom = Math.min(h, Math.max(box.top + minBoxPx, box.bottom + dy));
                    } else if (dragMode == MODE_BR) {
                        box.right = Math.min(w, Math.max(box.left + minBoxPx, box.right + dx));
                        box.bottom = Math.min(h, Math.max(box.top + minBoxPx, box.bottom + dy));
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragMode = MODE_NONE;
                    return true;
            }
            return false;
        }

        private boolean near(float x, float y, float tx, float ty) {
            return Math.hypot(x - tx, y - ty) <= cornerSlop;
        }
    }
}
