package com.zygisk_enc.RecorderX;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.customview.widget.ExploreByTouchHelper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Thin hardware-accelerated 2D Canvas host executing Rust UI draw commands
public class RustUiView extends View {
    public interface ActionListener {
        void onUiAction(int actionId, int arg);
    }

    private final RustUiBridge bridge = new RustUiBridge();
    private ByteBuffer cmdBuf = ByteBuffer.allocateDirect(65_536).order(ByteOrder.nativeOrder());
    private final String[] stringTable = new String[RustUiBridge.STR_COUNT];

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rectScratch = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private final Map<Long, Shader> linearShaderCache = new HashMap<>(32);
    private final Map<Long, Shader> radialShaderCache = new HashMap<>(16);
    private final RustUiAccessibilityHelper a11yHelper;

    private final Typeface tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface tfBold = Typeface.create("sans-serif-medium", Typeface.BOLD);
    private final Typeface tfMonoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

    private ActionListener actionListener;
    private float leftInsetPx = 0f;
    private float rightInsetPx = 0f;
    private float topInsetPx = 0f;
    private float bottomInsetPx = 0f;
    private long lastFrameMs = 0L;

    public RustUiView(Context context) {
        super(context);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        for (int i = 0; i < stringTable.length; i++) {
            stringTable[i] = "";
        }
        bridge.create();
        a11yHelper = new RustUiAccessibilityHelper(this);
        ViewCompat.setAccessibilityDelegate(this, a11yHelper);
        setFocusable(true);
    }

    public void setActionListener(@Nullable ActionListener listener) {
        this.actionListener = listener;
    }

    public void setInsets(float leftPx, float topPx, float rightPx, float bottomPx) {
        if (leftInsetPx != leftPx || rightInsetPx != rightPx || topInsetPx != topPx || bottomInsetPx != bottomPx) {
            leftInsetPx = leftPx;
            rightInsetPx = rightPx;
            topInsetPx = topPx;
            bottomInsetPx = bottomPx;
            updateViewport();
            invalidate();
        }
    }

    public void setString(int strId, @Nullable String value) {
        if (strId >= 0 && strId < stringTable.length) {
            stringTable[strId] = value != null ? value : "";
            if (strId == 103 || strId == 104) {
                updateAboutMetrics();
            } else if (strId == 110) {
                updateOverlayNoteHeight();
            }
        }
    }

    public void syncState(int[] stateInts) {
        bridge.syncState(stateInts);
        a11yHelper.invalidateRoot();
        invalidate();
    }

    @Override
    protected boolean dispatchHoverEvent(MotionEvent event) {
        return a11yHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return a11yHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event);
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, @Nullable Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        a11yHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
    }

    public boolean dismissModalIfOpen() {
        if (bridge.dismissModal()) {
            a11yHelper.invalidateRoot();
            invalidate();
            return true;
        }
        return false;
    }

    public void release() {
        bridge.destroy();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateViewport();
    }

    // Width left between side bars and cutouts in landscape
    private int contentWidth() {
        return Math.round(getWidth() - leftInsetPx - rightInsetPx);
    }

    private void updateViewport() {
        int w = contentWidth();
        int h = getHeight();
        if (w > 0 && h > 0) {
            float density = getResources().getDisplayMetrics().density;
            bridge.setViewport(w, h, density, topInsetPx, bottomInsetPx);
            updateAboutMetrics();
            updateOverlayNoteHeight();
        }
    }

    private void updateAboutMetrics() {
        int w = contentWidth();
        if (w <= 0 || !bridge.isReady()) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float contentW = Math.max(w - 32f * density, 240f * density);
        float cardW = Math.min(contentW, 348f * density);
        float innerW = Math.max(1f, cardW - 32f * density);
        float sizePx = 11.5f * density;
        float bodyH = measureWrappedTextHeight(stringTable[103], innerW, sizePx, RustUiBridge.WEIGHT_REGULAR);
        float thanksH = measureWrappedTextHeight(stringTable[104], innerW, sizePx, RustUiBridge.WEIGHT_REGULAR);
        bridge.setAboutMetrics(bodyH, thanksH);
    }

    private void updateOverlayNoteHeight() {
        int w = contentWidth();
        if (w <= 0 || !bridge.isReady()) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float contentW = Math.max(w - 32f * density, 240f * density);
        float noteW = contentW - 28f * density;
        bridge.setOverlayNoteHeight(measureWrappedTextHeight(
                stringTable[110], noteW, 11.5f * density, RustUiBridge.WEIGHT_REGULAR));
    }

    private float measureWrappedTextHeight(String text, float maxW, float sizePx, int weight) {
        if (text == null || text.isEmpty()) {
            return 0f;
        }
        int widthPx = Math.max(1, Math.round(maxW));
        textPaint.setTextSize(sizePx);
        textPaint.setTextAlign(Paint.Align.LEFT);
        if (weight == RustUiBridge.WEIGHT_MONO_BOLD) {
            textPaint.setTypeface(tfMonoBold);
        } else if (weight == RustUiBridge.WEIGHT_BOLD) {
            textPaint.setTypeface(tfBold);
        } else {
            textPaint.setTypeface(tfRegular);
        }
        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint, widthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.18f)
                .setIncludePad(false)
                .build();
        return layout.getHeight();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!bridge.isReady()) {
            return false;
        }
        int action = event.getActionMasked();
        int mapped;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mapped = 0;
                break;
            case MotionEvent.ACTION_UP:
                mapped = 1;
                break;
            case MotionEvent.ACTION_MOVE:
                mapped = 2;
                break;
            case MotionEvent.ACTION_CANCEL:
                mapped = 3;
                break;
            default:
                return true;
        }
        int[] acts = bridge.onTouch(mapped, event.getX() - leftInsetPx, event.getY(), event.getEventTime());
        if (acts != null && actionListener != null) {
            for (int i = 0; i + 1 < acts.length; i += 2) {
                actionListener.onUiAction(acts[i], acts[i + 1]);
            }
        }
        if (mapped == 1) {
            a11yHelper.invalidateRoot();
        }
        invalidate();
        return true;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (!bridge.isReady()) {
            canvas.drawColor(0xFF000000);
            return;
        }
        long nowMs = SystemClock.uptimeMillis();
        float dtMs = lastFrameMs == 0L ? 16.0f : Math.min(50.0f, Math.max(1.0f, nowMs - lastFrameMs));
        lastFrameMs = nowMs;

        int res = bridge.tickAndDraw(dtMs, cmdBuf);
        if (res < 0) {
            int needed = -res;
            cmdBuf = ByteBuffer.allocateDirect(Math.max(needed + 4096, cmdBuf.capacity() * 2))
                    .order(ByteOrder.nativeOrder());
            res = bridge.tickAndDraw(0f, cmdBuf);
        }
        if (res <= 0) {
            return;
        }

        boolean needsNext = (res & RustUiBridge.DRAW_FLAG_NEEDS_NEXT_FRAME) != 0;
        int byteLen = res & RustUiBridge.DRAW_LEN_MASK;
        canvas.save();
        canvas.translate(leftInsetPx, 0f);
        executeDrawCommands(canvas, byteLen);
        canvas.restore();

        if (needsNext) {
            postInvalidateOnAnimation();
        } else {
            lastFrameMs = 0L;
        }
    }

    private void executeDrawCommands(Canvas canvas, int byteLen) {
        cmdBuf.position(0);
        cmdBuf.limit(byteLen);
        int clipDepth = 0;

        while (cmdBuf.hasRemaining()) {
            int op = cmdBuf.get() & 0xFF;
            switch (op) {
                case RustUiBridge.OP_CLEAR: {
                    int color = cmdBuf.getInt();
                    canvas.drawColor(color);
                    break;
                }
                case RustUiBridge.OP_ROUND_RECT: {
                    float x = cmdBuf.getFloat();
                    float y = cmdBuf.getFloat();
                    float w = cmdBuf.getFloat();
                    float h = cmdBuf.getFloat();
                    float r = cmdBuf.getFloat();
                    int fill = cmdBuf.getInt();
                    int stroke = cmdBuf.getInt();
                    float strokeW = cmdBuf.getFloat();
                    rectScratch.set(x, y, x + w, y + h);
                    if (fill != 0) {
                        fillPaint.setShader(null);
                        fillPaint.setColor(fill);
                        canvas.drawRoundRect(rectScratch, r, r, fillPaint);
                    }
                    if (stroke != 0 && strokeW > 0f) {
                        strokePaint.setColor(stroke);
                        strokePaint.setStrokeWidth(strokeW);
                        canvas.drawRoundRect(rectScratch, r, r, strokePaint);
                    }
                    break;
                }
                case RustUiBridge.OP_GRADIENT_ROUND_RECT: {
                    float x = cmdBuf.getFloat();
                    float y = cmdBuf.getFloat();
                    float w = cmdBuf.getFloat();
                    float h = cmdBuf.getFloat();
                    float r = cmdBuf.getFloat();
                    int topCol = cmdBuf.getInt();
                    int botCol = cmdBuf.getInt();
                    int stroke = cmdBuf.getInt();
                    float strokeW = cmdBuf.getFloat();
                    rectScratch.set(x, y, x + w, y + h);
                    if (topCol == botCol) {
                        fillPaint.setShader(null);
                        fillPaint.setColor(topCol);
                    } else {
                        Shader shader = getCachedLinearShader(topCol, botCol);
                        shaderMatrix.setScale(1f, Math.max(1f, h));
                        shaderMatrix.postTranslate(x, y);
                        shader.setLocalMatrix(shaderMatrix);
                        fillPaint.setShader(shader);
                    }
                    canvas.drawRoundRect(rectScratch, r, r, fillPaint);
                    fillPaint.setShader(null);
                    if (stroke != 0 && strokeW > 0f) {
                        strokePaint.setColor(stroke);
                        strokePaint.setStrokeWidth(strokeW);
                        canvas.drawRoundRect(rectScratch, r, r, strokePaint);
                    }
                    break;
                }
                case RustUiBridge.OP_CIRCLE: {
                    float cx = cmdBuf.getFloat();
                    float cy = cmdBuf.getFloat();
                    float r = cmdBuf.getFloat();
                    int fill = cmdBuf.getInt();
                    int stroke = cmdBuf.getInt();
                    float strokeW = cmdBuf.getFloat();
                    if (fill != 0) {
                        fillPaint.setShader(null);
                        fillPaint.setColor(fill);
                        canvas.drawCircle(cx, cy, r, fillPaint);
                    }
                    if (stroke != 0 && strokeW > 0f) {
                        strokePaint.setColor(stroke);
                        strokePaint.setStrokeWidth(strokeW);
                        canvas.drawCircle(cx, cy, r, strokePaint);
                    }
                    break;
                }
                case RustUiBridge.OP_LINE: {
                    float x1 = cmdBuf.getFloat();
                    float y1 = cmdBuf.getFloat();
                    float x2 = cmdBuf.getFloat();
                    float y2 = cmdBuf.getFloat();
                    int color = cmdBuf.getInt();
                    float width = cmdBuf.getFloat();
                    strokePaint.setColor(color);
                    strokePaint.setStrokeWidth(width);
                    canvas.drawLine(x1, y1, x2, y2, strokePaint);
                    break;
                }
                case RustUiBridge.OP_TEXT: {
                    float x = cmdBuf.getFloat();
                    float y = cmdBuf.getFloat();
                    float maxW = cmdBuf.getFloat();
                    float sizePx = cmdBuf.getFloat();
                    int color = cmdBuf.getInt();
                    int align = cmdBuf.get() & 0xFF;
                    int weight = cmdBuf.get() & 0xFF;
                    int strId = cmdBuf.getShort() & 0xFFFF;
                    if (strId < stringTable.length) {
                        String txt = stringTable[strId];
                        if (txt != null && !txt.isEmpty()) {
                            drawFormattedText(canvas, txt, x, y, maxW, sizePx, color, align, weight);
                        }
                    }
                    break;
                }
                case RustUiBridge.OP_CLIP_RECT: {
                    float x = cmdBuf.getFloat();
                    float y = cmdBuf.getFloat();
                    float w = cmdBuf.getFloat();
                    float h = cmdBuf.getFloat();
                    canvas.save();
                    canvas.clipRect(x, y, x + w, y + h);
                    clipDepth++;
                    break;
                }
                case RustUiBridge.OP_RESTORE_CLIP: {
                    if (clipDepth > 0) {
                        canvas.restore();
                        clipDepth--;
                    }
                    break;
                }
                case RustUiBridge.OP_RADIAL_GLOW: {
                    float cx = cmdBuf.getFloat();
                    float cy = cmdBuf.getFloat();
                    float radius = Math.max(1f, cmdBuf.getFloat());
                    int centerCol = cmdBuf.getInt();
                    int edgeCol = cmdBuf.getInt();
                    Shader shader = getCachedRadialShader(centerCol, edgeCol);
                    shaderMatrix.setScale(radius, radius);
                    shaderMatrix.postTranslate(cx, cy);
                    shader.setLocalMatrix(shaderMatrix);
                    fillPaint.setShader(shader);
                    canvas.drawCircle(cx, cy, radius, fillPaint);
                    fillPaint.setShader(null);
                    break;
                }
                case RustUiBridge.OP_TEXT_WRAP: {
                    float x = cmdBuf.getFloat();
                    float y = cmdBuf.getFloat();
                    float maxW = cmdBuf.getFloat();
                    float sizePx = cmdBuf.getFloat();
                    int color = cmdBuf.getInt();
                    int align = cmdBuf.get() & 0xFF;
                    int weight = cmdBuf.get() & 0xFF;
                    int strId = cmdBuf.getShort() & 0xFFFF;
                    if (strId < stringTable.length) {
                        String txt = stringTable[strId];
                        if (txt != null && !txt.isEmpty()) {
                            drawWrappedText(canvas, txt, x, y, maxW, sizePx, color, align, weight);
                        }
                    }
                    break;
                }
                default:
                    cmdBuf.position(byteLen);
                    break;
            }
        }
        while (clipDepth > 0) {
            canvas.restore();
            clipDepth--;
        }
    }

    private void drawFormattedText(
            Canvas canvas,
            String text,
            float x,
            float y,
            float maxW,
            float sizePx,
            int color,
            int align,
            int weight) {
        textPaint.setTextSize(sizePx);
        textPaint.setColor(color);
        if (weight == RustUiBridge.WEIGHT_MONO_BOLD) {
            textPaint.setTypeface(tfMonoBold);
        } else if (weight == RustUiBridge.WEIGHT_BOLD) {
            textPaint.setTypeface(tfBold);
        } else {
            textPaint.setTypeface(tfRegular);
        }

        if (align == RustUiBridge.ALIGN_CENTER) {
            textPaint.setTextAlign(Paint.Align.CENTER);
        } else if (align == RustUiBridge.ALIGN_RIGHT) {
            textPaint.setTextAlign(Paint.Align.RIGHT);
        } else {
            textPaint.setTextAlign(Paint.Align.LEFT);
        }

        // Shrink long translations up to 30% before cutting them off
        float textW = maxW > 0f ? textPaint.measureText(text) : 0f;
        if (maxW > 0f && textW * 0.7f > maxW * 0.99f && align != RustUiBridge.ALIGN_CENTER && text.indexOf(' ') > 0) {
            drawTwoLineText(canvas, text, x, y, maxW, sizePx, align);
            return;
        }
        if (maxW > 0f && textW > maxW) {
            float fitted = sizePx * Math.max(0.7f, maxW / textW * 0.99f);
            textPaint.setTextSize(fitted);
            // Some fonts do not scale evenly, so measure again and trim further
            while (textPaint.measureText(text) > maxW && fitted > sizePx * 0.65f) {
                fitted *= 0.98f;
                textPaint.setTextSize(fitted);
            }
        }
        CharSequence ellipsized = maxW > 0f
                ? TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END)
                : text;
        canvas.drawText(ellipsized, 0, ellipsized.length(), x, y, textPaint);
    }

    // Fit long row labels on two smaller lines centred on the original line
    private void drawTwoLineText(
            Canvas canvas, String text, float x, float y, float maxW, float sizePx, int align) {
        boolean right = align == RustUiBridge.ALIGN_RIGHT;
        textPaint.setTextSize(sizePx * 0.8f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        StaticLayout layout = StaticLayout.Builder
                .obtain(text, 0, text.length(), textPaint, Math.max(1, Math.round(maxW)))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(right ? TextDirectionHeuristics.RTL : TextDirectionHeuristics.LTR)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
        canvas.save();
        canvas.translate(right ? x - maxW : x, y - sizePx * 0.35f - layout.getHeight() * 0.5f);
        layout.draw(canvas);
        canvas.restore();
    }

    private void drawWrappedText(
            Canvas canvas,
            String text,
            float x,
            float y,
            float maxW,
            float sizePx,
            int color,
            int align,
            int weight) {
        int widthPx = Math.max(1, Math.round(maxW));
        textPaint.setTextSize(sizePx);
        textPaint.setColor(color);
        textPaint.setTextAlign(Paint.Align.LEFT);
        if (weight == RustUiBridge.WEIGHT_MONO_BOLD) {
            textPaint.setTypeface(tfMonoBold);
        } else if (weight == RustUiBridge.WEIGHT_BOLD) {
            textPaint.setTypeface(tfBold);
        } else {
            textPaint.setTypeface(tfRegular);
        }

        Layout.Alignment layoutAlign = Layout.Alignment.ALIGN_NORMAL;
        if (align == RustUiBridge.ALIGN_CENTER) {
            layoutAlign = Layout.Alignment.ALIGN_CENTER;
        } else if (align == RustUiBridge.ALIGN_RIGHT) {
            layoutAlign = Layout.Alignment.ALIGN_OPPOSITE;
        }

        StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), textPaint, widthPx)
                .setAlignment(layoutAlign)
                .setLineSpacing(0f, 1.18f)
                .setIncludePad(false)
                .build();
        canvas.save();
        canvas.translate(x, y);
        layout.draw(canvas);
        canvas.restore();
    }

    private Shader getCachedLinearShader(int topCol, int botCol) {
        long key = (((long) topCol) << 32) | (botCol & 0xFFFFFFFFL);
        Shader shader = linearShaderCache.get(key);
        if (shader == null) {
            if (linearShaderCache.size() >= 32) {
                linearShaderCache.clear();
            }
            shader = new LinearGradient(0f, 0f, 0f, 1f, topCol, botCol, Shader.TileMode.CLAMP);
            linearShaderCache.put(key, shader);
        }
        return shader;
    }

    private Shader getCachedRadialShader(int centerCol, int edgeCol) {
        long key = (((long) centerCol) << 32) | (edgeCol & 0xFFFFFFFFL);
        Shader shader = radialShaderCache.get(key);
        if (shader == null) {
            if (radialShaderCache.size() >= 16) {
                radialShaderCache.clear();
            }
            shader = new RadialGradient(0f, 0f, 1f, centerCol, edgeCol, Shader.TileMode.CLAMP);
            radialShaderCache.put(key, shader);
        }
        return shader;
    }

    private String labelForA11yId(int id) {
        switch (id) {
            case 1: return stringTable[2];
            case 2: return stringTable[3];
            case 3: return stringTable[4];
            case 5: return stringTable[100];
            case 10: return stringTable[7];
            case 11: return stringTable[8];
            case 12: return stringTable[9];
            case 40: return stringTable[12];
            case 41: return stringTable[17];
            case 42: return stringTable[18];
            case 43: return stringTable[19];
            case 44: return stringTable[21];
            case 45: return stringTable[26];
            case 46: return stringTable[30];
            case 47: return stringTable[37];
            case 48: return stringTable[44];
            case 49: return stringTable[52];
            case 50: return stringTable[94];
            case 51: return stringTable[56];
            case 52: return stringTable[61];
            case 53: return stringTable[90];
            case 54: return stringTable[66];
            case 55: return stringTable[71];
            case 56: return stringTable[72];
            case 57: return stringTable[74];
            case 58: return stringTable[77];
            case 59: return stringTable[78];
            case 60: return stringTable[81];
            case 61: return stringTable[85];
            case 62: return stringTable[86];
            case 63: return stringTable[95];
            case 64: return stringTable[99];
            case 67: return stringTable[105];
            case 68: return stringTable[106];
            case 69: return stringTable[107];
            case 70: return stringTable[108] + ". " + stringTable[109];
            case 71: return stringTable[107];
            default:
                if (id >= 20 && id < 32) {
                    return stringTable[10] + " " + (id - 19);
                }
                return stringTable[0];
        }
    }

    private final class RustUiAccessibilityHelper extends ExploreByTouchHelper {
        private int[] cachedNodes = new int[0];

        RustUiAccessibilityHelper(@NonNull View host) {
            super(host);
        }

        private void refreshNodes() {
            int[] nodes = bridge.getA11yNodes();
            cachedNodes = nodes != null ? nodes : new int[0];
        }

        @Override
        protected int getVirtualViewAt(float viewX, float y) {
            refreshNodes();
            float x = viewX - leftInsetPx;
            for (int i = cachedNodes.length - 5; i >= 0; i -= 5) {
                int l = cachedNodes[i + 1];
                int t = cachedNodes[i + 2];
                int r = cachedNodes[i + 3];
                int b = cachedNodes[i + 4];
                if (x >= l && x <= r && y >= t && y <= b) {
                    return cachedNodes[i];
                }
            }
            return HOST_ID;
        }

        @Override
        protected void getVisibleVirtualViews(List<Integer> virtualViewIds) {
            refreshNodes();
            for (int i = 0; i + 4 < cachedNodes.length; i += 5) {
                virtualViewIds.add(cachedNodes[i]);
            }
        }

        @Override
        protected void onPopulateNodeForVirtualView(int virtualViewId, @NonNull AccessibilityNodeInfoCompat node) {
            String desc = labelForA11yId(virtualViewId);
            node.setContentDescription(desc != null && !desc.isEmpty() ? desc : "Control");
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK);
            node.setClickable(true);
            Rect bounds = new Rect(0, 0, 1, 1);
            for (int i = 0; i + 4 < cachedNodes.length; i += 5) {
                if (cachedNodes[i] == virtualViewId) {
                    bounds.set(cachedNodes[i + 1], cachedNodes[i + 2], cachedNodes[i + 3], cachedNodes[i + 4]);
                    break;
                }
            }
            bounds.offset(Math.round(leftInsetPx), 0);
            node.setBoundsInParent(bounds);
        }

        @Override
        protected boolean onPerformActionForVirtualView(int virtualViewId, int action, @Nullable Bundle arguments) {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                int[] acts = bridge.activateA11yNode(virtualViewId);
                if (acts != null && actionListener != null) {
                    for (int i = 0; i + 1 < acts.length; i += 2) {
                        actionListener.onUiAction(acts[i], acts[i + 1]);
                    }
                }
                invalidateVirtualView(virtualViewId);
                invalidate();
                return true;
            }
            return false;
        }
    }
}
