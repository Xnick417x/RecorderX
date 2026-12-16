package com.zygisk_enc.RecorderX;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

public class RegionCropPipeline {
    private static final String TAG = "RecorderX_Crop";

    public interface CropRectProvider {
        Rect getCropRect(int sourceWidth, int sourceHeight);
    }

    private static final int SURFACE_MODE_UNSET = 0;
    private static final int SURFACE_MODE_HARDWARE = 1;
    private static final int SURFACE_MODE_SOFTWARE = 2;

    private final int sourceWidth;
    private final int sourceHeight;
    private final Surface outputSurface;
    private final Rect dstRect;
    private final CropRectProvider rectProvider;
    private final Paint drawPaint;
    private final Object pipelineLock = new Object();
    private final AtomicBoolean active = new AtomicBoolean(false);

    private HandlerThread cropThread;
    private Handler cropHandler;
    private ImageReader imageReader;
    private Bitmap fallbackBitmap;
    private int surfaceMode = SURFACE_MODE_UNSET;

    public RegionCropPipeline(
            int sourceWidth,
            int sourceHeight,
            int outputWidth,
            int outputHeight,
            Surface outputSurface,
            CropRectProvider rectProvider) {
        this.sourceWidth = Math.max(2, sourceWidth);
        this.sourceHeight = Math.max(2, sourceHeight);
        this.outputSurface = outputSurface;
        this.dstRect = new Rect(0, 0, Math.max(2, outputWidth), Math.max(2, outputHeight));
        this.rectProvider = rectProvider;
        this.drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    }

    public Surface start() {
        cropThread = new HandlerThread("RecorderX_Crop");
        cropThread.start();
        cropHandler = new Handler(cropThread.getLooper());

        long usage = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
                | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT;
        try {
            imageReader = ImageReader.newInstance(
                    sourceWidth, sourceHeight, PixelFormat.RGBA_8888, 3, usage);
        } catch (Throwable t) {
            Log.w(TAG, "HardwareBuffer ImageReader unavailable, using default: " + t.getMessage());
            imageReader = ImageReader.newInstance(
                    sourceWidth, sourceHeight, PixelFormat.RGBA_8888, 3);
        }
        surfaceMode = SURFACE_MODE_UNSET;
        active.set(true);
        imageReader.setOnImageAvailableListener(this::onImageAvailable, cropHandler);
        return imageReader.getSurface();
    }

    private void onImageAvailable(ImageReader reader) {
        synchronized (pipelineLock) {
            if (!active.get() || reader != imageReader || outputSurface == null || !outputSurface.isValid()) {
                drainQuietly(reader);
                return;
            }
            Image image = null;
            try {
                image = reader.acquireLatestImage();
                if (image == null) return;
                Rect srcRect = sanitizeRect(rectProvider.getCropRect(image.getWidth(), image.getHeight()),
                        image.getWidth(), image.getHeight());
                if (surfaceMode != SURFACE_MODE_SOFTWARE && blitHardware(image, srcRect)) {
                    surfaceMode = SURFACE_MODE_HARDWARE;
                } else if (surfaceMode != SURFACE_MODE_HARDWARE) {
                    blitSoftware(image, srcRect);
                    surfaceMode = SURFACE_MODE_SOFTWARE;
                }
            } catch (Exception e) {
                if (active.get()) {
                    Log.w(TAG, "Crop frame failed: " + e.getMessage());
                }
            } finally {
                if (image != null) {
                    try { image.close(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private boolean blitHardware(Image image, Rect srcRect) {
        HardwareBuffer hb = null;
        Bitmap hwBitmap = null;
        Canvas canvas = null;
        try {
            hb = image.getHardwareBuffer();
            if (hb == null) return false;
            hwBitmap = Bitmap.wrapHardwareBuffer(hb, null);
            if (hwBitmap == null) return false;
            canvas = outputSurface.lockHardwareCanvas();
            canvas.drawBitmap(hwBitmap, srcRect, dstRect, drawPaint);
            outputSurface.unlockCanvasAndPost(canvas);
            canvas = null;
            return true;
        } catch (Throwable t) {
            if (canvas != null) {
                try { outputSurface.unlockCanvasAndPost(canvas); } catch (Exception ignored) {}
            }
            return false;
        } finally {
            if (hwBitmap != null) {
                try { hwBitmap.recycle(); } catch (Exception ignored) {}
            }
            if (hb != null) {
                try { hb.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void blitSoftware(Image image, Rect srcRect) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length == 0) return;
        ByteBuffer buffer = planes[0].getBuffer();
        int pixelStride = planes[0].getPixelStride();
        int rowStride = planes[0].getRowStride();
        int width = image.getWidth();
        int height = image.getHeight();
        int rowPadding = rowStride - pixelStride * width;
        int bufWidth = width + (pixelStride > 0 ? rowPadding / pixelStride : 0);
        if (fallbackBitmap == null
                || fallbackBitmap.getWidth() != bufWidth
                || fallbackBitmap.getHeight() != height) {
            if (fallbackBitmap != null) {
                fallbackBitmap.recycle();
            }
            fallbackBitmap = Bitmap.createBitmap(bufWidth, height, Bitmap.Config.ARGB_8888);
        }
        buffer.rewind();
        fallbackBitmap.copyPixelsFromBuffer(buffer);
        Canvas canvas = null;
        try {
            canvas = outputSurface.lockCanvas(null);
            canvas.drawBitmap(fallbackBitmap, srcRect, dstRect, drawPaint);
            outputSurface.unlockCanvasAndPost(canvas);
            canvas = null;
        } finally {
            if (canvas != null) {
                try { outputSurface.unlockCanvasAndPost(canvas); } catch (Exception ignored) {}
            }
        }
    }

    private Rect sanitizeRect(Rect r, int w, int h) {
        if (r == null) return new Rect(0, 0, w, h);
        int left = Math.max(0, Math.min(r.left, Math.max(0, w - 16)));
        int top = Math.max(0, Math.min(r.top, Math.max(0, h - 16)));
        int right = Math.max(left + 16, Math.min(r.right, w));
        int bottom = Math.max(top + 16, Math.min(r.bottom, h));
        return new Rect(left, top, right, bottom);
    }

    private void drainQuietly(ImageReader reader) {
        try {
            Image img = reader.acquireLatestImage();
            if (img != null) img.close();
        } catch (Exception ignored) {}
    }

    public void stop() {
        active.set(false);
        synchronized (pipelineLock) {
            if (imageReader != null) {
                try { imageReader.setOnImageAvailableListener(null, null); } catch (Exception ignored) {}
                try { imageReader.close(); } catch (Exception ignored) {}
                imageReader = null;
            }
            if (fallbackBitmap != null) {
                try { fallbackBitmap.recycle(); } catch (Exception ignored) {}
                fallbackBitmap = null;
            }
            surfaceMode = SURFACE_MODE_UNSET;
        }
        if (cropThread != null) {
            cropThread.quitSafely();
            try { cropThread.join(500); } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            cropThread = null;
            cropHandler = null;
        }
    }
}
