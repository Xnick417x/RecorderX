//! Zero-EGL native `AImageReader` + `ANativeWindow` crop pipeline.
//!
//! Captures RGBA_8888 frames from `VirtualDisplay`, crops directly in Rust via
//! `crop::crop_rgba_8888` (ARM64 NEON contiguous row `memcpy` when 1:1), and posts
//! straight to the video encoder's input `ANativeWindow` — zero EGL, zero Java `Bitmap` GC.

use std::ffi::c_void;
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

use crate::crop::{crop_rgba_8888, PixelRect};
use crate::ndk::media::{ANativeWindow, NativeWindow, AMEDIA_OK, WINDOW_FORMAT_RGBA_8888};
use crate::ndk::sys::DynLib;

#[repr(C)]
pub struct AImageReader {
    _private: [u8; 0],
}
#[repr(C)]
pub struct AImage {
    _private: [u8; 0],
}

#[repr(C)]
pub struct AImageReaderImageListener {
    pub context: *mut c_void,
    pub on_image_available: Option<unsafe extern "C" fn(*mut c_void, *mut AImageReader)>,
}

const AIMAGE_FORMAT_RGBA_8888: i32 = 1;
const AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN: u64 = 0x3;

pub struct ImageReaderApi {
    pub new: unsafe extern "C" fn(i32, i32, i32, i32, *mut *mut AImageReader) -> i32,
    pub new_with_usage:
        Option<unsafe extern "C" fn(i32, i32, i32, u64, i32, *mut *mut AImageReader) -> i32>,
    pub delete: unsafe extern "C" fn(*mut AImageReader),
    pub get_window: unsafe extern "C" fn(*mut AImageReader, *mut *mut ANativeWindow) -> i32,
    pub set_listener:
        unsafe extern "C" fn(*mut AImageReader, *mut AImageReaderImageListener) -> i32,
    pub acquire_latest: unsafe extern "C" fn(*mut AImageReader, *mut *mut AImage) -> i32,

    pub image_delete: unsafe extern "C" fn(*mut AImage),
    pub image_get_width: unsafe extern "C" fn(*const AImage, *mut i32) -> i32,
    pub image_get_height: unsafe extern "C" fn(*const AImage, *mut i32) -> i32,
    pub image_get_plane_data:
        unsafe extern "C" fn(*const AImage, i32, *mut *mut u8, *mut i32) -> i32,
    pub image_get_plane_row_stride: unsafe extern "C" fn(*const AImage, i32, *mut i32) -> i32,
}

static IMAGE_API: OnceLock<Result<ImageReaderApi, String>> = OnceLock::new();

pub fn image_reader_api() -> Result<&'static ImageReaderApi, String> {
    IMAGE_API
        .get_or_init(|| {
            let lib = DynLib::open("libmediandk.so")?;
            unsafe {
                Ok(ImageReaderApi {
                    new: lib.sym("AImageReader_new")?,
                    new_with_usage: lib.opt_sym("AImageReader_newWithUsage"),
                    delete: lib.sym("AImageReader_delete")?,
                    get_window: lib.sym("AImageReader_getWindow")?,
                    set_listener: lib.sym("AImageReader_setImageListener")?,
                    acquire_latest: lib.sym("AImageReader_acquireLatestImage")?,
                    image_delete: lib.sym("AImage_delete")?,
                    image_get_width: lib.sym("AImage_getWidth")?,
                    image_get_height: lib.sym("AImage_getHeight")?,
                    image_get_plane_data: lib.sym("AImage_getPlaneData")?,
                    image_get_plane_row_stride: lib.sym("AImage_getPlaneRowStride")?,
                })
            }
        })
        .as_ref()
        .map_err(Clone::clone)
}

struct CropContext {
    api: &'static ImageReaderApi,
    active: AtomicBool,
    output_window: NativeWindow,
    output_width: u32,
    output_height: u32,
    crop_rect: Mutex<PixelRect>,
    callback_lock: Mutex<()>,
}

/// Safe RAII Zero-EGL crop pipeline running natively on `AImageReader`'s callback thread.
pub struct NativeCropPipeline {
    reader: *mut AImageReader,
    api: &'static ImageReaderApi,
    ctx: Arc<CropContext>,
    ctx_raw: *const CropContext,
}

unsafe impl Send for NativeCropPipeline {}

impl NativeCropPipeline {
    pub fn start(
        source_width: u32,
        source_height: u32,
        output_width: u32,
        output_height: u32,
        initial_crop: PixelRect,
        output_window: NativeWindow,
    ) -> Result<(Self, NativeWindow), String> {
        let api = image_reader_api()?;
        output_window.set_buffers_geometry(output_width, output_height, WINDOW_FORMAT_RGBA_8888)?;

        let mut reader: *mut AImageReader = ptr::null_mut();
        let rc = if let Some(new_usage) = api.new_with_usage {
            let r = unsafe {
                new_usage(
                    source_width.max(2) as i32,
                    source_height.max(2) as i32,
                    AIMAGE_FORMAT_RGBA_8888,
                    AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN,
                    3,
                    &mut reader,
                )
            };
            if r == AMEDIA_OK && !reader.is_null() {
                r
            } else {
                unsafe {
                    (api.new)(
                        source_width.max(2) as i32,
                        source_height.max(2) as i32,
                        AIMAGE_FORMAT_RGBA_8888,
                        3,
                        &mut reader,
                    )
                }
            }
        } else {
            unsafe {
                (api.new)(
                    source_width.max(2) as i32,
                    source_height.max(2) as i32,
                    AIMAGE_FORMAT_RGBA_8888,
                    3,
                    &mut reader,
                )
            }
        };

        if rc != AMEDIA_OK || reader.is_null() {
            return Err(format!("AImageReader_new failed: {rc}"));
        }

        let mut raw_win: *mut ANativeWindow = ptr::null_mut();
        let win_rc = unsafe { (api.get_window)(reader, &mut raw_win) };
        if win_rc != AMEDIA_OK || raw_win.is_null() {
            unsafe { (api.delete)(reader) };
            return Err(format!("AImageReader_getWindow failed: {win_rc}"));
        }
        let input_window = match unsafe { NativeWindow::from_borrowed_raw(raw_win) } {
            Ok(w) => w,
            Err(e) => {
                unsafe { (api.delete)(reader) };
                return Err(e);
            }
        };

        let ctx = Arc::new(CropContext {
            api,
            active: AtomicBool::new(true),
            output_window,
            output_width,
            output_height,
            crop_rect: Mutex::new(initial_crop),
            callback_lock: Mutex::new(()),
        });

        // Hold an extra Arc ref for the C listener callback, reclaimed strictly in Drop after clearing listener.
        let ctx_raw = Arc::into_raw(Arc::clone(&ctx));
        let mut listener = AImageReaderImageListener {
            context: ctx_raw as *mut c_void,
            on_image_available: Some(on_image_available_trampoline),
        };
        let lrc = unsafe { (api.set_listener)(reader, &mut listener) };
        if lrc != AMEDIA_OK {
            unsafe {
                let _ = Arc::from_raw(ctx_raw);
                (api.delete)(reader);
            }
            return Err(format!("AImageReader_setImageListener failed: {lrc}"));
        }

        Ok((
            Self {
                reader,
                api,
                ctx,
                ctx_raw,
            },
            input_window,
        ))
    }

    /// Live-updates the crop rectangle while recording (used by the external `MOVE AREA` drag pill).
    pub fn update_crop_rect(&self, rect: PixelRect) {
        if let Ok(mut guard) = self.ctx.crop_rect.lock() {
            *guard = rect;
        }
    }
}

unsafe extern "C" fn on_image_available_trampoline(
    context: *mut c_void,
    reader: *mut AImageReader,
) {
    if context.is_null() || reader.is_null() {
        return;
    }
    let ctx = &*(context as *const CropContext);
    let _guard = match ctx.callback_lock.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    let mut img: *mut AImage = ptr::null_mut();
    let rc = (ctx.api.acquire_latest)(reader, &mut img);
    if rc != AMEDIA_OK || img.is_null() {
        return;
    }

    if ctx.active.load(Ordering::Acquire) {
        let mut src_w: i32 = 0;
        let mut src_h: i32 = 0;
        let mut row_stride: i32 = 0;
        let mut data_ptr: *mut u8 = ptr::null_mut();
        let mut data_len: i32 = 0;

        let ok = (ctx.api.image_get_width)(img, &mut src_w) == AMEDIA_OK
            && (ctx.api.image_get_height)(img, &mut src_h) == AMEDIA_OK
            && (ctx.api.image_get_plane_row_stride)(img, 0, &mut row_stride) == AMEDIA_OK
            && (ctx.api.image_get_plane_data)(img, 0, &mut data_ptr, &mut data_len) == AMEDIA_OK
            && !data_ptr.is_null()
            && src_w > 0
            && src_h > 0
            && row_stride > 0
            && data_len > 0;

        if ok {
            let src_slice = std::slice::from_raw_parts(data_ptr, data_len as usize);
            let rect = ctx
                .crop_rect
                .lock()
                .map(|r| *r)
                .unwrap_or(PixelRect {
                    left: 0,
                    top: 0,
                    right: src_w as u32,
                    bottom: src_h as u32,
                });

            let _ = ctx.output_window.lock_and_write(|dst, dst_w, dst_h, dst_stride| {
                crop_rgba_8888(
                    src_slice,
                    src_w as u32,
                    src_h as u32,
                    row_stride as usize,
                    rect,
                    dst,
                    dst_w.min(ctx.output_width),
                    dst_h.min(ctx.output_height),
                    dst_stride,
                )
            });
        }
    }

    (ctx.api.image_delete)(img);
}

impl Drop for NativeCropPipeline {
    fn drop(&mut self) {
        self.ctx.active.store(false, Ordering::Release);
        if !self.reader.is_null() {
            let mut empty = AImageReaderImageListener {
                context: ptr::null_mut(),
                on_image_available: None,
            };
            unsafe {
                let _ = (self.api.set_listener)(self.reader, &mut empty);
                // Delete reader WITHOUT holding callback_lock so any in-flight callback
                // can finish cleanly (seeing active == false) before AImageReader_delete joins.
                (self.api.delete)(self.reader);
            }
            self.reader = ptr::null_mut();
            // Synchronize with any final callback release before reclaiming the context Arc.
            drop(self.ctx.callback_lock.lock());
            if !self.ctx_raw.is_null() {
                unsafe {
                    let _ = Arc::from_raw(self.ctx_raw);
                }
                self.ctx_raw = ptr::null();
            }
        }
    }
}
