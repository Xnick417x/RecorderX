//! Safe RAII wrappers for Android NDK `libmediandk.so` (`AMediaFormat`, `AMediaCodec`, `AMediaMuxer`)
//! and `libandroid.so` (`ANativeWindow`).
//!
//! All native pointers are owned by Rust types with deterministic `Drop` implementations,
//! eliminating native codec/format/window/muxer leaks on error or cancellation paths.

use std::ffi::{c_char, c_void, CStr, CString};
use std::ptr;
use std::sync::OnceLock;

use crate::ndk::sys::DynLib;

// Opaque Android NDK handles
#[repr(C)]
pub struct AMediaFormat {
    _private: [u8; 0],
}
#[repr(C)]
pub struct AMediaCodec {
    _private: [u8; 0],
}
#[repr(C)]
pub struct AMediaMuxer {
    _private: [u8; 0],
}
#[repr(C)]
pub struct ANativeWindow {
    _private: [u8; 0],
}

#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct AMediaCodecBufferInfo {
    pub offset: i32,
    pub size: i32,
    pub presentation_time_us: i64,
    pub flags: u32,
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ANativeWindowBuffer {
    pub width: i32,
    pub height: i32,
    pub stride: i32, // in pixels
    pub format: i32,
    pub bits: *mut c_void,
    pub reserved: [u32; 6],
}

impl Default for ANativeWindowBuffer {
    fn default() -> Self {
        Self {
            width: 0,
            height: 0,
            stride: 0,
            format: 0,
            bits: ptr::null_mut(),
            reserved: [0; 6],
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct ARect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

pub const AMEDIA_OK: i32 = 0;
pub const AMEDIACODEC_INFO_TRY_AGAIN_LATER: isize = -1;
pub const AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED: isize = -2;
pub const AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED: isize = -3;
pub const AMEDIACODEC_CONFIGURE_FLAG_ENCODE: u32 = 1;
pub const AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4: i32 = 0;

pub const COLOR_FORMAT_SURFACE: i32 = 0x7F00_0789;
pub const AAC_OBJECT_LC: i32 = 2;
pub const WINDOW_FORMAT_RGBA_8888: i32 = 1;

pub struct MediaNdkApi {
    // AMediaFormat
    pub format_new: unsafe extern "C" fn() -> *mut AMediaFormat,
    pub format_delete: unsafe extern "C" fn(*mut AMediaFormat) -> i32,
    pub format_set_string: unsafe extern "C" fn(*mut AMediaFormat, *const c_char, *const c_char),
    pub format_set_int32: unsafe extern "C" fn(*mut AMediaFormat, *const c_char, i32),
    pub format_set_int64: unsafe extern "C" fn(*mut AMediaFormat, *const c_char, i64),
    pub format_set_float: unsafe extern "C" fn(*mut AMediaFormat, *const c_char, f32),
    pub format_get_int32: unsafe extern "C" fn(*mut AMediaFormat, *const c_char, *mut i32) -> bool,
    pub format_get_string:
        unsafe extern "C" fn(*mut AMediaFormat, *const c_char, *mut *const c_char) -> bool,
    pub format_get_buffer:
        unsafe extern "C" fn(*mut AMediaFormat, *const c_char, *mut *mut c_void, *mut usize) -> bool,
    pub format_to_string: unsafe extern "C" fn(*mut AMediaFormat) -> *const c_char,

    // AMediaCodec
    pub codec_create_encoder_by_type: unsafe extern "C" fn(*const c_char) -> *mut AMediaCodec,
    pub codec_create_by_name: unsafe extern "C" fn(*const c_char) -> *mut AMediaCodec,
    pub codec_delete: unsafe extern "C" fn(*mut AMediaCodec) -> i32,
    pub codec_configure: unsafe extern "C" fn(
        *mut AMediaCodec,
        *const AMediaFormat,
        *mut ANativeWindow,
        *mut c_void,
        u32,
    ) -> i32,
    pub codec_create_input_surface:
        unsafe extern "C" fn(*mut AMediaCodec, *mut *mut ANativeWindow) -> i32,
    pub codec_start: unsafe extern "C" fn(*mut AMediaCodec) -> i32,
    pub codec_stop: unsafe extern "C" fn(*mut AMediaCodec) -> i32,
    pub codec_dequeue_input_buffer: unsafe extern "C" fn(*mut AMediaCodec, i64) -> isize,
    pub codec_get_input_buffer:
        unsafe extern "C" fn(*mut AMediaCodec, usize, *mut usize) -> *mut u8,
    pub codec_queue_input_buffer:
        unsafe extern "C" fn(*mut AMediaCodec, usize, isize, usize, u64, u32) -> i32,
    pub codec_dequeue_output_buffer:
        unsafe extern "C" fn(*mut AMediaCodec, *mut AMediaCodecBufferInfo, i64) -> isize,
    pub codec_get_output_buffer:
        unsafe extern "C" fn(*mut AMediaCodec, usize, *mut usize) -> *mut u8,
    pub codec_release_output_buffer: unsafe extern "C" fn(*mut AMediaCodec, usize, bool) -> i32,
    pub codec_get_output_format: unsafe extern "C" fn(*mut AMediaCodec) -> *mut AMediaFormat,
    pub codec_signal_eos: unsafe extern "C" fn(*mut AMediaCodec) -> i32,
    pub codec_set_parameters: Option<unsafe extern "C" fn(*mut AMediaCodec, *const AMediaFormat) -> i32>,
    pub codec_get_name: Option<unsafe extern "C" fn(*mut AMediaCodec, *mut *mut c_char) -> i32>,
    pub codec_release_name: Option<unsafe extern "C" fn(*mut AMediaCodec, *mut c_char)>,

    // AMediaMuxer
    pub muxer_new: unsafe extern "C" fn(i32, i32) -> *mut AMediaMuxer,
    pub muxer_delete: unsafe extern "C" fn(*mut AMediaMuxer) -> i32,
    pub muxer_add_track: unsafe extern "C" fn(*mut AMediaMuxer, *const AMediaFormat) -> isize,
    pub muxer_start: unsafe extern "C" fn(*mut AMediaMuxer) -> i32,
    pub muxer_stop: unsafe extern "C" fn(*mut AMediaMuxer) -> i32,
    pub muxer_write_sample_data:
        unsafe extern "C" fn(*mut AMediaMuxer, usize, *const u8, *const AMediaCodecBufferInfo) -> i32,
}

pub struct AndroidWindowApi {
    pub acquire: unsafe extern "C" fn(*mut ANativeWindow),
    pub release: unsafe extern "C" fn(*mut ANativeWindow),
    pub set_buffers_geometry: unsafe extern "C" fn(*mut ANativeWindow, i32, i32, i32) -> i32,
    pub lock: unsafe extern "C" fn(*mut ANativeWindow, *mut ANativeWindowBuffer, *mut ARect) -> i32,
    pub unlock_and_post: unsafe extern "C" fn(*mut ANativeWindow) -> i32,
    pub to_surface: unsafe extern "C" fn(*mut c_void, *mut ANativeWindow) -> *mut c_void,
    pub from_surface: unsafe extern "C" fn(*mut c_void, *mut c_void) -> *mut ANativeWindow,
}

static MEDIA_API: OnceLock<Result<MediaNdkApi, String>> = OnceLock::new();
static WINDOW_API: OnceLock<Result<AndroidWindowApi, String>> = OnceLock::new();

pub fn media_api() -> Result<&'static MediaNdkApi, String> {
    MEDIA_API
        .get_or_init(|| {
            let lib = DynLib::open("libmediandk.so")?;
            unsafe {
                Ok(MediaNdkApi {
                    format_new: lib.sym("AMediaFormat_new")?,
                    format_delete: lib.sym("AMediaFormat_delete")?,
                    format_set_string: lib.sym("AMediaFormat_setString")?,
                    format_set_int32: lib.sym("AMediaFormat_setInt32")?,
                    format_set_int64: lib.sym("AMediaFormat_setInt64")?,
                    format_set_float: lib.sym("AMediaFormat_setFloat")?,
                    format_get_int32: lib.sym("AMediaFormat_getInt32")?,
                    format_get_string: lib.sym("AMediaFormat_getString")?,
                    format_get_buffer: lib.sym("AMediaFormat_getBuffer")?,
                    format_to_string: lib.sym("AMediaFormat_toString")?,

                    codec_create_encoder_by_type: lib.sym("AMediaCodec_createEncoderByType")?,
                    codec_create_by_name: lib.sym("AMediaCodec_createCodecByName")?,
                    codec_delete: lib.sym("AMediaCodec_delete")?,
                    codec_configure: lib.sym("AMediaCodec_configure")?,
                    codec_create_input_surface: lib.sym("AMediaCodec_createInputSurface")?,
                    codec_start: lib.sym("AMediaCodec_start")?,
                    codec_stop: lib.sym("AMediaCodec_stop")?,
                    codec_dequeue_input_buffer: lib.sym("AMediaCodec_dequeueInputBuffer")?,
                    codec_get_input_buffer: lib.sym("AMediaCodec_getInputBuffer")?,
                    codec_queue_input_buffer: lib.sym("AMediaCodec_queueInputBuffer")?,
                    codec_dequeue_output_buffer: lib.sym("AMediaCodec_dequeueOutputBuffer")?,
                    codec_get_output_buffer: lib.sym("AMediaCodec_getOutputBuffer")?,
                    codec_release_output_buffer: lib.sym("AMediaCodec_releaseOutputBuffer")?,
                    codec_get_output_format: lib.sym("AMediaCodec_getOutputFormat")?,
                    codec_signal_eos: lib.sym("AMediaCodec_signalEndOfInputStream")?,
                    codec_set_parameters: lib.opt_sym("AMediaCodec_setParameters"),
                    codec_get_name: lib.opt_sym("AMediaCodec_getName"),
                    codec_release_name: lib.opt_sym("AMediaCodec_releaseName"),

                    muxer_new: lib.sym("AMediaMuxer_new")?,
                    muxer_delete: lib.sym("AMediaMuxer_delete")?,
                    muxer_add_track: lib.sym("AMediaMuxer_addTrack")?,
                    muxer_start: lib.sym("AMediaMuxer_start")?,
                    muxer_stop: lib.sym("AMediaMuxer_stop")?,
                    muxer_write_sample_data: lib.sym("AMediaMuxer_writeSampleData")?,
                })
            }
        })
        .as_ref()
        .map_err(Clone::clone)
}

pub fn window_api() -> Result<&'static AndroidWindowApi, String> {
    WINDOW_API
        .get_or_init(|| {
            let lib = DynLib::open("libandroid.so")?;
            unsafe {
                Ok(AndroidWindowApi {
                    acquire: lib.sym("ANativeWindow_acquire")?,
                    release: lib.sym("ANativeWindow_release")?,
                    set_buffers_geometry: lib.sym("ANativeWindow_setBuffersGeometry")?,
                    lock: lib.sym("ANativeWindow_lock")?,
                    unlock_and_post: lib.sym("ANativeWindow_unlockAndPost")?,
                    to_surface: lib.sym("ANativeWindow_toSurface")?,
                    from_surface: lib.sym("ANativeWindow_fromSurface")?,
                })
            }
        })
        .as_ref()
        .map_err(Clone::clone)
}

// ============================================================================
// Safe RAII Wrappers
// ============================================================================

pub struct MediaFormat {
    ptr: *mut AMediaFormat,
    api: &'static MediaNdkApi,
}

unsafe impl Send for MediaFormat {}

impl MediaFormat {
    pub fn new() -> Result<Self, String> {
        let api = media_api()?;
        let ptr = unsafe { (api.format_new)() };
        if ptr.is_null() {
            return Err("AMediaFormat_new returned null".into());
        }
        Ok(Self { ptr, api })
    }

    pub(crate) unsafe fn from_raw(ptr: *mut AMediaFormat, api: &'static MediaNdkApi) -> Result<Self, String> {
        if ptr.is_null() {
            return Err("null AMediaFormat".into());
        }
        Ok(Self { ptr, api })
    }

    pub fn set_string(&mut self, key: &str, value: &str) {
        if let (Ok(ck), Ok(cv)) = (CString::new(key), CString::new(value)) {
            unsafe { (self.api.format_set_string)(self.ptr, ck.as_ptr(), cv.as_ptr()) };
        }
    }

    pub fn set_i32(&mut self, key: &str, value: i32) {
        if let Ok(ck) = CString::new(key) {
            unsafe { (self.api.format_set_int32)(self.ptr, ck.as_ptr(), value) };
        }
    }

    pub fn set_i64(&mut self, key: &str, value: i64) {
        if let Ok(ck) = CString::new(key) {
            unsafe { (self.api.format_set_int64)(self.ptr, ck.as_ptr(), value) };
        }
    }

    pub fn set_f32(&mut self, key: &str, value: f32) {
        if let Ok(ck) = CString::new(key) {
            unsafe { (self.api.format_set_float)(self.ptr, ck.as_ptr(), value) };
        }
    }

    pub fn get_i32(&self, key: &str) -> Option<i32> {
        let ck = CString::new(key).ok()?;
        let mut out: i32 = 0;
        let ok = unsafe { (self.api.format_get_int32)(self.ptr, ck.as_ptr(), &mut out) };
        if ok { Some(out) } else { None }
    }

    pub fn get_string(&self, key: &str) -> Option<String> {
        let ck = CString::new(key).ok()?;
        let mut ptr: *const c_char = ptr::null();
        let ok = unsafe { (self.api.format_get_string)(self.ptr, ck.as_ptr(), &mut ptr) };
        if ok && !ptr.is_null() {
            Some(unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned())
        } else {
            None
        }
    }

    pub fn get_buffer(&self, key: &str) -> Option<Vec<u8>> {
        let ck = CString::new(key).ok()?;
        let mut data: *mut c_void = ptr::null_mut();
        let mut size: usize = 0;
        let ok = unsafe { (self.api.format_get_buffer)(self.ptr, ck.as_ptr(), &mut data, &mut size) };
        if ok && !data.is_null() && size > 0 {
            let slice = unsafe { std::slice::from_raw_parts(data as *const u8, size) };
            Some(slice.to_vec())
        } else {
            None
        }
    }

    /// Converts an Android `AMediaFormat` into an ISO BMFF `TrackConfig` for our pure-Rust fMP4 muxer.
    pub fn to_fmp4_track_config(
        &self,
        fallback_w: u32,
        fallback_h: u32,
        fallback_fps: u32,
    ) -> Result<crate::fmp4::TrackConfig, String> {
        let mime = self
            .get_string("mime")
            .ok_or_else(|| "AMediaFormat missing mime".to_string())?;
        let csd0 = self.get_buffer("csd-0");
        let csd1 = self.get_buffer("csd-1");
        let color = crate::fmp4::ColorMeta::from_android(
            self.get_i32("color-standard"),
            self.get_i32("color-transfer"),
            self.get_i32("color-range"),
        );

        match mime.as_str() {
            "video/avc" => {
                let w = if fallback_w > 0 {
                    fallback_w
                } else {
                    self.get_i32("width").unwrap_or(1280).max(16) as u32
                };
                let h = if fallback_h > 0 {
                    fallback_h
                } else {
                    self.get_i32("height").unwrap_or(720).max(16) as u32
                };
                let fps = self
                    .get_i32("frame-rate")
                    .map(|v| v.max(1) as u32)
                    .unwrap_or(fallback_fps.max(1));
                let avcc = crate::fmp4::build_avcc_from_csd(
                    csd0.as_deref().unwrap_or(&[]),
                    csd1.as_deref(),
                )?;
                Ok(crate::fmp4::TrackConfig::H264 {
                    width: w as u16,
                    height: h as u16,
                    fps,
                    avcc,
                    color,
                })
            }
            "video/hevc" => {
                let w = if fallback_w > 0 {
                    fallback_w
                } else {
                    self.get_i32("width").unwrap_or(1280).max(16) as u32
                };
                let h = if fallback_h > 0 {
                    fallback_h
                } else {
                    self.get_i32("height").unwrap_or(720).max(16) as u32
                };
                let fps = self
                    .get_i32("frame-rate")
                    .map(|v| v.max(1) as u32)
                    .unwrap_or(fallback_fps.max(1));
                let hvcc = crate::fmp4::build_hvcc_from_csd(
                    csd0.as_deref().unwrap_or(&[]),
                    csd1.as_deref(),
                )?;
                Ok(crate::fmp4::TrackConfig::Hevc {
                    width: w as u16,
                    height: h as u16,
                    fps,
                    hvcc,
                    color,
                })
            }
            "video/av01" => {
                let w = if fallback_w > 0 {
                    fallback_w
                } else {
                    self.get_i32("width").unwrap_or(1280).max(16) as u32
                };
                let h = if fallback_h > 0 {
                    fallback_h
                } else {
                    self.get_i32("height").unwrap_or(720).max(16) as u32
                };
                let fps = self
                    .get_i32("frame-rate")
                    .map(|v| v.max(1) as u32)
                    .unwrap_or(fallback_fps.max(1));
                let av1c = crate::fmp4::build_av1c_from_csd(csd0.as_deref().unwrap_or(&[]))?;
                Ok(crate::fmp4::TrackConfig::Av1 {
                    width: w as u16,
                    height: h as u16,
                    fps,
                    av1c,
                    color,
                })
            }
            "audio/mp4a-latm" => {
                let sample_rate = self.get_i32("sample-rate").unwrap_or(44_100).max(8_000) as u32;
                let channels = self.get_i32("channel-count").unwrap_or(2).clamp(1, 8) as u16;
                let bitrate_bps = self.get_i32("bitrate").unwrap_or(128_000).max(32_000) as u32;
                let asc = crate::fmp4::build_aac_asc(csd0.as_deref(), sample_rate, channels);
                Ok(crate::fmp4::TrackConfig::Aac {
                    sample_rate,
                    channels,
                    bitrate_bps,
                    asc,
                })
            }
            other => Err(format!("Unsupported fMP4 track mime: {other}")),
        }
    }

    pub fn describe(&self) -> String {
        unsafe {
            let p = (self.api.format_to_string)(self.ptr);
            if p.is_null() {
                "<null format>".to_string()
            } else {
                CStr::from_ptr(p).to_string_lossy().into_owned()
            }
        }
    }

    pub fn as_ptr(&self) -> *const AMediaFormat {
        self.ptr
    }
}

impl Drop for MediaFormat {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe {
                (self.api.format_delete)(self.ptr);
            }
            self.ptr = ptr::null_mut();
        }
    }
}

/// Safe RAII wrapper around `ANativeWindow*` (ref-counted via `acquire`/`release`).
pub struct NativeWindow {
    ptr: *mut ANativeWindow,
    api: &'static AndroidWindowApi,
}

unsafe impl Send for NativeWindow {}
unsafe impl Sync for NativeWindow {}

impl NativeWindow {
    /// Takes ownership of an already-acquired `ANativeWindow*` (e.g., from `AMediaCodec_createInputSurface`).
    pub unsafe fn from_owned_raw(ptr: *mut ANativeWindow) -> Result<Self, String> {
        if ptr.is_null() {
            return Err("null ANativeWindow".into());
        }
        Ok(Self {
            ptr,
            api: window_api()?,
        })
    }

    /// Acquires an additional reference to a borrowed `ANativeWindow*` (e.g., from `AImageReader_getWindow`).
    pub unsafe fn from_borrowed_raw(ptr: *mut ANativeWindow) -> Result<Self, String> {
        if ptr.is_null() {
            return Err("null ANativeWindow".into());
        }
        let api = window_api()?;
        (api.acquire)(ptr);
        Ok(Self { ptr, api })
    }

    pub fn clone_ref(&self) -> Self {
        unsafe { (self.api.acquire)(self.ptr) };
        Self {
            ptr: self.ptr,
            api: self.api,
        }
    }

    pub fn as_ptr(&self) -> *mut ANativeWindow {
        self.ptr
    }

    pub fn set_buffers_geometry(&self, width: u32, height: u32, format: i32) -> Result<(), String> {
        let rc = unsafe {
            (self.api.set_buffers_geometry)(self.ptr, width as i32, height as i32, format)
        };
        if rc != 0 {
            Err(format!("ANativeWindow_setBuffersGeometry failed: {rc}"))
        } else {
            Ok(())
        }
    }

    /// Locks the window for CPU pixel writes and guarantees `unlockAndPost` on closure exit.
    pub fn lock_and_write<F>(&self, f: F) -> Result<(), String>
    where
        F: FnOnce(&mut [u8], u32, u32, usize) -> Result<(), &'static str>,
    {
        let mut buf = ANativeWindowBuffer::default();
        let rc = unsafe { (self.api.lock)(self.ptr, &mut buf, ptr::null_mut()) };
        if rc != 0 {
            return Err(format!("ANativeWindow_lock failed: {rc}"));
        }
        if buf.bits.is_null() || buf.width <= 0 || buf.height <= 0 || buf.stride <= 0 {
            unsafe {
                (self.api.unlock_and_post)(self.ptr);
            }
            return Err("ANativeWindow_lock returned invalid buffer".into());
        }
        let row_stride_bytes = (buf.stride as usize) * 4;
        let total_bytes = row_stride_bytes * (buf.height as usize);
        let slice = unsafe { std::slice::from_raw_parts_mut(buf.bits as *mut u8, total_bytes) };
        let res = f(slice, buf.width as u32, buf.height as u32, row_stride_bytes)
            .map_err(|e| e.to_string());
        let post_rc = unsafe { (self.api.unlock_and_post)(self.ptr) };
        res?;
        if post_rc != 0 {
            return Err(format!("ANativeWindow_unlockAndPost failed: {post_rc}"));
        }
        Ok(())
    }

    /// Converts this `ANativeWindow` into a Java `android.view.Surface` object via JNI.
    ///
    /// # Safety
    /// `jni_env` must be a valid `JNIEnv*` on the calling thread.
    pub unsafe fn to_java_surface(&self, jni_env: *mut c_void) -> *mut c_void {
        (self.api.to_surface)(jni_env, self.ptr)
    }
}

impl Drop for NativeWindow {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe {
                (self.api.release)(self.ptr);
            }
            self.ptr = ptr::null_mut();
        }
    }
}

pub enum DequeueOutput {
    TryAgainLater,
    OutputFormatChanged(MediaFormat),
    OutputBuffersChanged,
    Buffer {
        index: usize,
        info: AMediaCodecBufferInfo,
    },
    Error(i32),
}

pub struct MediaCodec {
    ptr: *mut AMediaCodec,
    api: &'static MediaNdkApi,
    started: bool,
}

unsafe impl Send for MediaCodec {}
unsafe impl Sync for MediaCodec {}

impl MediaCodec {
    pub fn create_encoder_by_type(mime: &str) -> Result<Self, String> {
        let api = media_api()?;
        let cmime = CString::new(mime).map_err(|_| format!("invalid mime: {mime}"))?;
        let ptr = unsafe { (api.codec_create_encoder_by_type)(cmime.as_ptr()) };
        if ptr.is_null() {
            return Err(format!("AMediaCodec_createEncoderByType({mime}) returned null"));
        }
        Ok(Self {
            ptr,
            api,
            started: false,
        })
    }

    pub fn create_by_name(name: &str) -> Result<Self, String> {
        let api = media_api()?;
        let cname = CString::new(name).map_err(|_| format!("invalid codec name: {name}"))?;
        let ptr = unsafe { (api.codec_create_by_name)(cname.as_ptr()) };
        if ptr.is_null() {
            return Err(format!("AMediaCodec_createCodecByName({name}) returned null"));
        }
        Ok(Self {
            ptr,
            api,
            started: false,
        })
    }

    pub fn name(&self) -> String {
        if let (Some(get_fn), Some(rel_fn)) = (self.api.codec_get_name, self.api.codec_release_name) {
            let mut raw: *mut c_char = ptr::null_mut();
            let rc = unsafe { get_fn(self.ptr, &mut raw) };
            if rc == AMEDIA_OK && !raw.is_null() {
                let s = unsafe { CStr::from_ptr(raw).to_string_lossy().into_owned() };
                unsafe { rel_fn(self.ptr, raw) };
                return s;
            }
        }
        "unknown".to_string()
    }

    pub fn configure_encoder(&mut self, format: &MediaFormat) -> Result<(), String> {
        let rc = unsafe {
            (self.api.codec_configure)(
                self.ptr,
                format.as_ptr(),
                ptr::null_mut(),
                ptr::null_mut(),
                AMEDIACODEC_CONFIGURE_FLAG_ENCODE,
            )
        };
        if rc != AMEDIA_OK {
            return Err(format!("AMediaCodec_configure failed: {rc}"));
        }
        Ok(())
    }

    pub fn create_input_surface(&self) -> Result<NativeWindow, String> {
        let mut win: *mut ANativeWindow = ptr::null_mut();
        let rc = unsafe { (self.api.codec_create_input_surface)(self.ptr, &mut win) };
        if rc != AMEDIA_OK || win.is_null() {
            return Err(format!("AMediaCodec_createInputSurface failed: {rc}"));
        }
        unsafe { NativeWindow::from_owned_raw(win) }
    }

    pub fn start(&mut self) -> Result<(), String> {
        let rc = unsafe { (self.api.codec_start)(self.ptr) };
        if rc != AMEDIA_OK {
            return Err(format!("AMediaCodec_start failed: {rc}"));
        }
        self.started = true;
        Ok(())
    }

    pub fn stop(&mut self) {
        if self.started && !self.ptr.is_null() {
            unsafe {
                let _ = (self.api.codec_stop)(self.ptr);
            }
            self.started = false;
        }
    }

    pub fn signal_end_of_input_stream(&self) -> Result<(), String> {
        let rc = unsafe { (self.api.codec_signal_eos)(self.ptr) };
        if rc != AMEDIA_OK {
            Err(format!("AMediaCodec_signalEndOfInputStream failed: {rc}"))
        } else {
            Ok(())
        }
    }

    pub fn request_sync_frame(&self) {
        if let Some(set_params) = self.api.codec_set_parameters {
            if let Ok(mut fmt) = MediaFormat::new() {
                fmt.set_i32("request-sync", 0);
                unsafe {
                    let _ = set_params(self.ptr, fmt.as_ptr());
                }
            }
        }
    }

    pub fn set_suspended(&self, suspended: bool) {
        if let Some(set_params) = self.api.codec_set_parameters {
            if let Ok(mut fmt) = MediaFormat::new() {
                fmt.set_i32("drop-input-frames", if suspended { 1 } else { 0 });
                unsafe {
                    let _ = set_params(self.ptr, fmt.as_ptr());
                }
            }
        }
    }

    pub fn set_video_bitrate(&self, bitrate_bps: i32) -> bool {
        if bitrate_bps <= 0 {
            return false;
        }
        if let Some(set_params) = self.api.codec_set_parameters {
            if let Ok(mut fmt) = MediaFormat::new() {
                fmt.set_i32("video-bitrate", bitrate_bps);
                let rc = unsafe { set_params(self.ptr, fmt.as_ptr()) };
                return rc == AMEDIA_OK;
            }
        }
        false
    }

    pub fn dequeue_input_buffer(&self, timeout_us: i64) -> Option<usize> {
        let idx = unsafe { (self.api.codec_dequeue_input_buffer)(self.ptr, timeout_us) };
        if idx >= 0 {
            Some(idx as usize)
        } else {
            None
        }
    }

    /// Writes `data` into input buffer `index` and queues it to the encoder.
    pub fn queue_input_bytes(
        &self,
        index: usize,
        data: &[u8],
        pts_us: u64,
        flags: u32,
    ) -> Result<usize, String> {
        let mut cap: usize = 0;
        let ptr = unsafe { (self.api.codec_get_input_buffer)(self.ptr, index, &mut cap) };
        if ptr.is_null() {
            return Err("AMediaCodec_getInputBuffer returned null".into());
        }
        let to_copy = data.len().min(cap);
        if to_copy > 0 {
            unsafe {
                ptr::copy_nonoverlapping(data.as_ptr(), ptr, to_copy);
            }
        }
        let rc = unsafe {
            (self.api.codec_queue_input_buffer)(self.ptr, index, 0, to_copy, pts_us, flags)
        };
        if rc != AMEDIA_OK {
            return Err(format!("AMediaCodec_queueInputBuffer failed: {rc}"));
        }
        Ok(to_copy)
    }

    pub fn dequeue_output_buffer(&self, timeout_us: i64) -> DequeueOutput {
        let mut info = AMediaCodecBufferInfo::default();
        let idx = unsafe { (self.api.codec_dequeue_output_buffer)(self.ptr, &mut info, timeout_us) };
        if idx >= 0 {
            DequeueOutput::Buffer {
                index: idx as usize,
                info,
            }
        } else if idx == AMEDIACODEC_INFO_TRY_AGAIN_LATER {
            DequeueOutput::TryAgainLater
        } else if idx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED {
            let fmt_ptr = unsafe { (self.api.codec_get_output_format)(self.ptr) };
            match unsafe { MediaFormat::from_raw(fmt_ptr, self.api) } {
                Ok(fmt) => DequeueOutput::OutputFormatChanged(fmt),
                Err(_) => DequeueOutput::Error(-1),
            }
        } else if idx == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED {
            DequeueOutput::OutputBuffersChanged
        } else {
            DequeueOutput::Error(idx as i32)
        }
    }

    /// Copies encoded bytes out of `index` and always releases the output buffer back to the codec.
    pub fn read_and_release_output_buffer(
        &self,
        index: usize,
        info: &AMediaCodecBufferInfo,
    ) -> Result<Vec<u8>, String> {
        let mut out_cap: usize = 0;
        let ptr = unsafe { (self.api.codec_get_output_buffer)(self.ptr, index, &mut out_cap) };
        let res = if ptr.is_null() || info.size <= 0 || info.offset < 0 {
            Ok(Vec::new())
        } else {
            let start = info.offset as usize;
            let end = start.saturating_add(info.size as usize);
            if end <= out_cap {
                let slice = unsafe { std::slice::from_raw_parts(ptr.add(start), info.size as usize) };
                Ok(slice.to_vec())
            } else {
                Err(format!(
                    "codec output bounds out of range: {start}..{end} > {out_cap}"
                ))
            }
        };
        unsafe {
            let _ = (self.api.codec_release_output_buffer)(self.ptr, index, false);
        }
        res
    }
}

impl Drop for MediaCodec {
    fn drop(&mut self) {
        self.stop();
        if !self.ptr.is_null() {
            unsafe {
                let _ = (self.api.codec_delete)(self.ptr);
            }
            self.ptr = ptr::null_mut();
        }
    }
}

pub struct MediaMuxer {
    ptr: *mut AMediaMuxer,
    api: &'static MediaNdkApi,
    started: bool,
}

unsafe impl Send for MediaMuxer {}

impl MediaMuxer {
    pub fn new_mp4(fd: i32) -> Result<Self, String> {
        let api = media_api()?;
        let ptr = unsafe { (api.muxer_new)(fd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4) };
        if ptr.is_null() {
            return Err(format!("AMediaMuxer_new(fd={fd}) returned null"));
        }
        Ok(Self {
            ptr,
            api,
            started: false,
        })
    }

    pub fn add_track(&mut self, format: &MediaFormat) -> Result<i32, String> {
        let idx = unsafe { (self.api.muxer_add_track)(self.ptr, format.as_ptr()) };
        if idx < 0 {
            return Err(format!("AMediaMuxer_addTrack failed: {idx}"));
        }
        Ok(idx as i32)
    }

    pub fn start(&mut self) -> Result<(), String> {
        let rc = unsafe { (self.api.muxer_start)(self.ptr) };
        if rc != AMEDIA_OK {
            return Err(format!("AMediaMuxer_start failed: {rc}"));
        }
        self.started = true;
        Ok(())
    }

    pub fn write_sample(
        &mut self,
        track_index: i32,
        data: &[u8],
        pts_us: i64,
        flags: u32,
    ) -> Result<(), String> {
        if !self.started || track_index < 0 || data.is_empty() {
            return Ok(());
        }
        let info = AMediaCodecBufferInfo {
            offset: 0,
            size: data.len() as i32,
            presentation_time_us: pts_us,
            flags,
        };
        let rc = unsafe {
            (self.api.muxer_write_sample_data)(self.ptr, track_index as usize, data.as_ptr(), &info)
        };
        if rc != AMEDIA_OK {
            return Err(format!(
                "AMediaMuxer_writeSampleData(track={track_index}, size={}, pts={pts_us}) failed: {rc}",
                data.len()
            ));
        }
        Ok(())
    }

    pub fn stop(&mut self) -> Result<(), String> {
        if !self.started {
            return Ok(());
        }
        self.started = false;
        let rc = unsafe { (self.api.muxer_stop)(self.ptr) };
        if rc != AMEDIA_OK {
            Err(format!("AMediaMuxer_stop failed: {rc}"))
        } else {
            Ok(())
        }
    }
}

impl Drop for MediaMuxer {
    fn drop(&mut self) {
        let _ = self.stop();
        if !self.ptr.is_null() {
            unsafe {
                let _ = (self.api.muxer_delete)(self.ptr);
            }
            self.ptr = ptr::null_mut();
        }
    }
}
