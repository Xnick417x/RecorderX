package com.zygisk_enc.RecorderX;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.Slider;

// Shared theme, accent, and floating overlay surface styling helpers
public final class GlassStyleHelper {

    public static final int THEME_MODE_LIGHT = 0;
    public static final int THEME_MODE_DARK = 1;
    public static final int THEME_MODE_AMOLED_MONO = 2;

    public static final int DEFAULT_ACCENT_INDEX = 6;

    private static final int[] ACCENT_COLORS = {
            Color.parseColor("#FBBF24"), // 0: Amber Yellow (Default)
            Color.parseColor("#9575CD"), // 1: Lavender Purple
            Color.parseColor("#10B981"), // 2: Emerald Green
            Color.parseColor("#EF4444"), // 3: Sunset Red
            Color.parseColor("#3B82F6"), // 4: Ocean Blue
            Color.parseColor("#EC4899"), // 5: Sakura Pink
            Color.parseColor("#06B6D4"), // 6: Cyan/Teal
            Color.parseColor("#7C3AED"), // 7: Deep Violet
            Color.parseColor("#84CC16"), // 8: Lime Green
            Color.parseColor("#F97316"), // 9: Vibrant Orange
            Color.parseColor("#6366F1"), // 10: Indigo
            Color.parseColor("#F43F5E")  // 11: Rose Pink
    };

    private GlassStyleHelper() {}

    public static int getAccentColorCount() {
        return ACCENT_COLORS.length;
    }

    public static int getActiveAccentIndex(@NonNull Context context) {
        int index = context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .getInt("accent_color_index", DEFAULT_ACCENT_INDEX);
        if (index < 0 || index >= ACCENT_COLORS.length) {
            return DEFAULT_ACCENT_INDEX;
        }
        return index;
    }

    public static int getAccentColorAt(int index) {
        if (index < 0 || index >= ACCENT_COLORS.length) {
            return ACCENT_COLORS[DEFAULT_ACCENT_INDEX];
        }
        return ACCENT_COLORS[index];
    }

    public static int getResolvedThemeMode(@NonNull Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE);
        if (prefs.getBoolean("is_manual_theme", false)) {
            int mode = prefs.getInt("theme_mode", THEME_MODE_DARK);
            if (mode >= THEME_MODE_LIGHT && mode <= THEME_MODE_AMOLED_MONO) {
                return mode;
            }
            return THEME_MODE_DARK;
        }
        int nightMask = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightMask == Configuration.UI_MODE_NIGHT_YES
                ? THEME_MODE_DARK
                : THEME_MODE_LIGHT;
    }

    public static boolean isAmoledMonoTheme(@NonNull Context context) {
        return getResolvedThemeMode(context) == THEME_MODE_AMOLED_MONO;
    }

    public static int getActiveAccentColor(@NonNull Context context) {
        if (isAmoledMonoTheme(context)) {
            return Color.WHITE;
        }
        return ACCENT_COLORS[getActiveAccentIndex(context)];
    }

    public static boolean isDarkTheme(@NonNull Context context) {
        return getResolvedThemeMode(context) != THEME_MODE_LIGHT;
    }

    public static final int UI_THEME_AMOLED = 0;
    public static final int UI_THEME_FROST = 1;
    public static final int UI_THEME_SLATE = 2;

    public static int getUiTheme(@NonNull Context context) {
        int val = context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .getInt("ui_theme", UI_THEME_AMOLED);
        return (val >= UI_THEME_AMOLED && val <= UI_THEME_SLATE) ? val : UI_THEME_AMOLED;
    }

    public static void setUiTheme(@NonNull Context context, int uiTheme) {
        int clamped = Math.max(UI_THEME_AMOLED, Math.min(UI_THEME_SLATE, uiTheme));
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("ui_theme", clamped)
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", THEME_MODE_DARK)
                .apply();
    }

    public static void setActiveAccentIndex(@NonNull Context context, int accentIndex) {
        int clamped = (accentIndex >= 0 && accentIndex < ACCENT_COLORS.length)
                ? accentIndex
                : DEFAULT_ACCENT_INDEX;
        context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE)
                .edit()
                .putInt("accent_color_index", clamped)
                .putBoolean("is_manual_theme", true)
                .putInt("theme_mode", THEME_MODE_DARK)
                .apply();
    }

    public static boolean isFrostFlavor(@NonNull Context context) {
        return getUiTheme(context) == UI_THEME_FROST;
    }

    @NonNull
    public static Drawable createThemedOverlayDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor) {
        int uiTheme = getUiTheme(context);
        if (uiTheme == UI_THEME_FROST) {
            float density = context.getResources().getDisplayMetrics().density;
            float radiusPx = cornerRadiusDp * density;
            float strokePx = Math.max(1f, 1.35f * density);
            int smokedFill = withAlpha(blendColors(0xFF111C2E, accentColor, 0.24f), 178);
            int sheenTop = Color.argb(56, 255, 255, 255);
            int topBorder = blendColors(Color.argb(195, 255, 255, 255), withAlpha(accentColor, 235), 0.40f);
            int midBorder = withAlpha(accentColor, 145);
            int bottomBorder = withAlpha(accentColor, 76);
            return new SpecularGlassDrawable(
                    radiusPx, strokePx, smokedFill, sheenTop, topBorder, midBorder, bottomBorder);
        }
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        if (uiTheme == UI_THEME_SLATE) {
            int slateBg = withAlpha(blendColors(0xFF1A222E, accentColor, 0.14f), 246);
            bg.setColor(slateBg);
            bg.setCornerRadius(dpToPx(context, cornerRadiusDp));
            bg.setStroke(Math.max(1, dpToPx(context, 1.4f)),
                    withAlpha(blendColors(0xFF475569, accentColor, 0.48f), 230));
        } else {
            bg.setColor(Color.argb(242, 0, 0, 0));
            bg.setCornerRadius(dpToPx(context, cornerRadiusDp));
            bg.setStroke(Math.max(1, dpToPx(context, 1.6f)), accentColor);
        }
        return bg;
    }

    public static int dpToPx(@NonNull Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    public static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return Color.argb(clamped, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static int blendColors(int baseColor, int overlayColor, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        float inv = 1f - t;
        int a = Math.round(Color.alpha(baseColor) * inv + Color.alpha(overlayColor) * t);
        int r = Math.round(Color.red(baseColor) * inv + Color.red(overlayColor) * t);
        int g = Math.round(Color.green(baseColor) * inv + Color.green(overlayColor) * t);
        int b = Math.round(Color.blue(baseColor) * inv + Color.blue(overlayColor) * t);
        return Color.argb(a, r, g, b);
    }

    // Creates a frosted card/pill drawable or pitch-black surface in AMOLED mode
    @NonNull
    public static Drawable createGlassDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean strongSurface) {
        float density = context.getResources().getDisplayMetrics().density;
        float radiusPx = cornerRadiusDp * density;
        float strokePx = Math.max(1f, 1.1f * density);
        if (isAmoledMonoTheme(context)) {
            return new SpecularGlassDrawable(
                    radiusPx,
                    strokePx,
                    Color.BLACK,
                    Color.TRANSPARENT,
                    Color.argb(strongSurface ? 175 : 130, 255, 255, 255),
                    Color.argb(86, 255, 255, 255),
                    Color.argb(64, 255, 255, 255));
        }

        int surfaceColor = ContextCompat.getColor(
                context, strongSurface ? R.color.glass_surface_strong : R.color.glass_surface);
        int sheenTopColor = ContextCompat.getColor(context, R.color.glass_sheen_top);
        int topBorderBase = ContextCompat.getColor(context, R.color.glass_border_top);
        int midBorder = ContextCompat.getColor(context, R.color.glass_border_mid);
        int bottomBorder = ContextCompat.getColor(context, R.color.glass_border_bottom);

        int topBorder = blendColors(topBorderBase, withAlpha(accentColor, Color.alpha(topBorderBase)), 0.14f);
        return new SpecularGlassDrawable(
                radiusPx, strokePx, surfaceColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    // Creates a compact glass pill drawable or pitch-black outlined pill
    @NonNull
    public static Drawable createGlassPillDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor) {
        float density = context.getResources().getDisplayMetrics().density;
        float radiusPx = cornerRadiusDp * density;
        float strokePx = Math.max(1f, density);
        if (isAmoledMonoTheme(context)) {
            return new SpecularGlassDrawable(
                    radiusPx,
                    strokePx,
                    Color.BLACK,
                    Color.TRANSPARENT,
                    Color.argb(175, 255, 255, 255),
                    Color.argb(115, 255, 255, 255),
                    Color.argb(88, 255, 255, 255));
        }

        int fillColor = ContextCompat.getColor(context, R.color.glass_pill_fill);
        int sheenTopColor = ContextCompat.getColor(context, R.color.glass_sheen_top);
        int topBorder = blendColors(
                ContextCompat.getColor(context, R.color.glass_border_top),
                withAlpha(accentColor, 220),
                0.28f);
        int midBorder = ContextCompat.getColor(context, R.color.glass_pill_border);
        int bottomBorder = ContextCompat.getColor(context, R.color.glass_border_bottom);

        return new SpecularGlassDrawable(
                radiusPx, strokePx, fillColor, sheenTopColor, topBorder, midBorder, bottomBorder);
    }

    // Creates an overlay surface matching active AMOLED, Frost, or Slate theme
    @NonNull
    public static Drawable createOverlayGlassDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean compactGlow) {
        if (isAmoledMonoTheme(context)) {
            float density = context.getResources().getDisplayMetrics().density;
            return new SpecularGlassDrawable(
                    cornerRadiusDp * density,
                    Math.max(1f, 1.25f * density),
                    Color.argb(186, 0, 0, 0),
                    Color.TRANSPARENT,
                    Color.argb(190, 255, 255, 255),
                    Color.argb(125, 255, 255, 255),
                    Color.argb(95, 255, 255, 255));
        }
        if (getUiTheme(context) == UI_THEME_AMOLED) {
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(Color.argb(186, 0, 0, 0));
            bg.setCornerRadius(dpToPx(context, cornerRadiusDp));
            bg.setStroke(Math.max(1, dpToPx(context, 1.6f)), withAlpha(accentColor, 225));
            return bg;
        }
        return createThemedOverlayDrawable(context, cornerRadiusDp, accentColor);
    }

    // Creates an overlay pill button matching active AMOLED, Frost, or Slate theme
    @NonNull
    public static Drawable createOverlayPillDrawable(
            @NonNull Context context,
            float cornerRadiusDp,
            int accentColor,
            boolean active) {
        float density = context.getResources().getDisplayMetrics().density;
        float radiusPx = cornerRadiusDp * density;
        if (isAmoledMonoTheme(context)) {
            float strokePx = Math.max(1f, (active ? 1.6f : 1.0f) * density);
            return new SpecularGlassDrawable(
                    radiusPx,
                    strokePx,
                    Color.argb(56, 0, 0, 0),
                    Color.TRANSPARENT,
                    active ? Color.WHITE : Color.argb(115, 255, 255, 255),
                    active ? Color.argb(230, 255, 255, 255) : Color.argb(75, 255, 255, 255),
                    active ? Color.argb(200, 255, 255, 255) : Color.argb(58, 255, 255, 255));
        }

        int uiTheme = getUiTheme(context);
        if (uiTheme == UI_THEME_FROST) {
            int baseFill = withAlpha(blendColors(0xFF1A2840, accentColor, 0.24f), active ? 185 : 112);
            int fillColor = active ? blendColors(baseFill, withAlpha(accentColor, 185), 0.38f) : baseFill;
            int sheenTopColor = Color.argb(active ? 62 : 42, 255, 255, 255);
            int topBorder = active ? withAlpha(accentColor, 235) : blendColors(Color.argb(150, 255, 255, 255), withAlpha(accentColor, 180), 0.50f);
            int midBorder = active ? withAlpha(accentColor, 155) : Color.argb(72, 255, 255, 255);
            int bottomBorder = Color.argb(42, 255, 255, 255);
            return new SpecularGlassDrawable(
                    radiusPx, Math.max(1f, density), fillColor, sheenTopColor, topBorder, midBorder, bottomBorder);
        }

        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(radiusPx);
        if (uiTheme == UI_THEME_SLATE) {
            int slateBase = blendColors(0xFF283446, accentColor, active ? 0.44f : 0.30f);
            bg.setColor(withAlpha(slateBase, 248));
            bg.setStroke(Math.max(1, dpToPx(context, active ? 1.5f : 1.1f)),
                    withAlpha(accentColor, active ? 245 : 185));
        } else {
            int fill = active ? withAlpha(accentColor, 52) : Color.argb(56, 0, 0, 0);
            bg.setColor(fill);
            bg.setStroke(Math.max(1, dpToPx(context, active ? 1.5f : 1.0f)),
                    withAlpha(accentColor, active ? 245 : 140));
        }
        return bg;
    }

    // Themes a Material Slider track and thumb halo with the active accent color
    public static void applySliderGlassAccent(
            @NonNull Slider slider,
            int accentColor,
            boolean isDark) {
        Context context = slider.getContext();
        if (isAmoledMonoTheme(context)) {
            slider.setTrackActiveTintList(ColorStateList.valueOf(Color.WHITE));
            slider.setTrackInactiveTintList(ColorStateList.valueOf(Color.TRANSPARENT));
            slider.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
            slider.setThumbStrokeColor(ColorStateList.valueOf(Color.BLACK));
            slider.setThumbStrokeWidth(Math.max(1f, 1.5f * context.getResources().getDisplayMetrics().density));
            slider.setHaloTintList(ColorStateList.valueOf(withAlpha(Color.WHITE, 44)));
            slider.setBackground(new AmoledSliderTrackOutlineDrawable(slider));
        } else {
            slider.setBackground(null);
            slider.setThumbStrokeWidth(0f);
            slider.setThumbStrokeColor(null);
            slider.setThumbTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.text_primary)));
            int inactiveTrackColor = isDark
                    ? Color.argb(46, 255, 255, 255)
                    : Color.argb(38, 15, 23, 42);
            slider.setTrackActiveTintList(ColorStateList.valueOf(accentColor));
            slider.setTrackInactiveTintList(ColorStateList.valueOf(inactiveTrackColor));
            slider.setHaloTintList(ColorStateList.valueOf(withAlpha(accentColor, isDark ? 64 : 52)));
        }
        slider.setTickVisible(false);
        slider.setLabelBehavior(LabelFormatter.LABEL_GONE);
    }

    private static final class AmoledSliderTrackOutlineDrawable extends Drawable {
        private final Slider slider;
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF outlineRect = new RectF();

        AmoledSliderTrackOutlineDrawable(@NonNull Slider slider) {
            this.slider = slider;
            float density = slider.getContext().getResources().getDisplayMetrics().density;
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(Math.max(1f, density));
            outlinePaint.setColor(Color.argb(145, 255, 255, 255));
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            int trackWidth = slider.getTrackWidth();
            int trackHeight = slider.getTrackHeight();
            int sidePad = slider.getTrackSidePadding();
            if (bounds.width() <= 0 || bounds.height() <= 0 || trackWidth <= 0 || trackHeight <= 0) {
                return;
            }
            float halfStroke = outlinePaint.getStrokeWidth() / 2f;
            float radius = trackHeight / 2f;
            float cy = bounds.top + bounds.height() / 2f;
            float left = Math.max(bounds.left + halfStroke, sidePad - radius + halfStroke);
            float right = Math.min(bounds.right - halfStroke, sidePad + trackWidth + radius - halfStroke);
            float top = cy - radius + halfStroke;
            float bottom = cy + radius - halfStroke;
            if (right <= left || bottom <= top) {
                return;
            }
            outlineRect.set(left, top, right, bottom);
            canvas.drawRoundRect(outlineRect, radius, radius, outlinePaint);
        }

        @Override
        public void setAlpha(int alpha) {
            outlinePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            outlinePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class SpecularGlassDrawable extends Drawable {
        private final float cornerRadius;
        private final float strokeWidth;
        private final int surfaceColor;
        private final int sheenTopColor;
        private final int topBorder;
        private final int midBorder;
        private final int bottomBorder;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF drawRect = new RectF();

        @Nullable
        private Shader sheenShader;
        @Nullable
        private Shader borderShader;

        SpecularGlassDrawable(
                float cornerRadius,
                float strokeWidth,
                int surfaceColor,
                int sheenTopColor,
                int topBorder,
                int midBorder,
                int bottomBorder) {
            this.cornerRadius = cornerRadius;
            this.strokeWidth = strokeWidth;
            this.surfaceColor = surfaceColor;
            this.sheenTopColor = sheenTopColor;
            this.topBorder = topBorder;
            this.midBorder = midBorder;
            this.bottomBorder = bottomBorder;

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(surfaceColor);

            sheenPaint.setStyle(Paint.Style.FILL);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokeWidth);
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            float half = strokeWidth / 2f;
            drawRect.set(
                    bounds.left + half,
                    bounds.top + half,
                    bounds.right - half,
                    bounds.bottom - half);

            if (bounds.height() <= 0) {
                sheenShader = null;
                borderShader = null;
                return;
            }

            if (sheenTopColor != Color.TRANSPARENT) {
                float sheenEndY = bounds.top + bounds.height() * 0.45f;
                sheenShader = new LinearGradient(
                        0f, bounds.top, 0f, sheenEndY,
                        sheenTopColor, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            } else {
                sheenShader = null;
            }

            borderShader = new LinearGradient(
                    0f, bounds.top, 0f, bounds.bottom,
                    new int[]{topBorder, midBorder, bottomBorder},
                    new float[]{0f, 0.42f, 1f},
                    Shader.TileMode.CLAMP);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;

            fillPaint.setColor(surfaceColor);
            canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, fillPaint);

            if (sheenShader != null) {
                sheenPaint.setShader(sheenShader);
                canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, sheenPaint);
            }

            if (borderShader != null) {
                strokePaint.setShader(borderShader);
                canvas.drawRoundRect(drawRect, cornerRadius, cornerRadius, strokePaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            sheenPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public void getOutline(@NonNull Outline outline) {
            Rect bounds = getBounds();
            if (!bounds.isEmpty()) {
                outline.setRoundRect(bounds, cornerRadius);
            }
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
