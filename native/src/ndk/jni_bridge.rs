//! Zero-dependency JNI bridge exporting `librecorderx_engine.so` symbols to
//! `com.zygisk_enc.RecorderX.NativeRecordingEngine`.
//!
//! Note: Because the package name contains an underscore (`zygisk_enc`), JNI mangling
//! escapes `_` as `_1`: `Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_*`.

use std::ffi::{c_char, c_void, CStr, CString};
use std::ptr;
use std::sync::Mutex;

use crate::config::{
    compute_dynamic_bitrate, resolve_crop_dimensions, resolve_screen_shaped_dimensions,
    AudioQuality, AudioSource, BitrateMode, CaptureMode, EngineConfig, NormalizedRect, VideoCodec,
};
use crate::crop::PixelRect;
use crate::naming::format_recording_filename;
use crate::ndk::session::NativeRecordingSession;
use crate::ndk::sys::monotonic_time_ms;
use crate::stats::{sample_gpu_percent, StatsTracker};
use crate::{log_e, log_i};

pub type JniEnvPtr = *mut *const *const c_void;
pub type JObject = *mut c_void;
pub type JClass = *mut c_void;
pub type JString = *mut c_void;
pub type JIntArray = *mut c_void;
pub type JBoolean = u8;
pub type JInt = i32;
pub type JLong = i64;
pub type JFloat = f32;

// Verified directly against JDK `jni.h` `struct JNINativeInterface_`
const JNI_VTABLE_NEW_STRING_UTF: usize = 167;
const JNI_VTABLE_GET_STRING_UTF_CHARS: usize = 169;
const JNI_VTABLE_RELEASE_STRING_UTF_CHARS: usize = 170;
const JNI_VTABLE_NEW_INT_ARRAY: usize = 179;
const JNI_VTABLE_SET_INT_ARRAY_REGION: usize = 211;
const JNI_VTABLE_GET_DIRECT_BUFFER_ADDRESS: usize = 230;
const JNI_VTABLE_GET_DIRECT_BUFFER_CAPACITY: usize = 231;

static STATS_TRACKER: Mutex<Option<StatsTracker>> = Mutex::new(None);

unsafe fn jni_new_string_utf(env: JniEnvPtr, text: &str) -> JString {
    if env.is_null() || (*env).is_null() {
        return ptr::null_mut();
    }
    let Ok(cstr) = CString::new(text) else {
        return ptr::null_mut();
    };
    let fn_ptr = *(*env).add(JNI_VTABLE_NEW_STRING_UTF);
    if fn_ptr.is_null() {
        return ptr::null_mut();
    }
    let f: unsafe extern "C" fn(JniEnvPtr, *const c_char) -> JString =
        std::mem::transmute(fn_ptr);
    f(env, cstr.as_ptr())
}

unsafe fn jni_get_string(env: JniEnvPtr, jstr: JString) -> Option<String> {
    if env.is_null() || (*env).is_null() || jstr.is_null() {
        return None;
    }
    let get_ptr = *(*env).add(JNI_VTABLE_GET_STRING_UTF_CHARS);
    let rel_ptr = *(*env).add(JNI_VTABLE_RELEASE_STRING_UTF_CHARS);
    if get_ptr.is_null() || rel_ptr.is_null() {
        return None;
    }
    let get_chars: unsafe extern "C" fn(JniEnvPtr, JString, *mut JBoolean) -> *const c_char =
        std::mem::transmute(get_ptr);
    let rel_chars: unsafe extern "C" fn(JniEnvPtr, JString, *const c_char) =
        std::mem::transmute(rel_ptr);

    let raw = get_chars(env, jstr, ptr::null_mut());
    if raw.is_null() {
        return None;
    }
    let owned = CStr::from_ptr(raw).to_string_lossy().into_owned();
    rel_chars(env, jstr, raw);
    Some(owned)
}

unsafe fn jni_new_int_array(env: JniEnvPtr, values: &[JInt]) -> JIntArray {
    if env.is_null() || (*env).is_null() {
        return ptr::null_mut();
    }
    let new_ptr = *(*env).add(JNI_VTABLE_NEW_INT_ARRAY);
    let set_ptr = *(*env).add(JNI_VTABLE_SET_INT_ARRAY_REGION);
    if new_ptr.is_null() || set_ptr.is_null() {
        return ptr::null_mut();
    }
    let new_arr: unsafe extern "C" fn(JniEnvPtr, JInt) -> JIntArray =
        std::mem::transmute(new_ptr);
    let set_region: unsafe extern "C" fn(JniEnvPtr, JIntArray, JInt, JInt, *const JInt) =
        std::mem::transmute(set_ptr);

    let arr = new_arr(env, values.len() as JInt);
    if arr.is_null() {
        return ptr::null_mut();
    }
    if !values.is_empty() {
        set_region(env, arr, 0, values.len() as JInt, values.as_ptr());
    }
    arr
}

unsafe fn jni_direct_buffer_slice<'a>(
    env: JniEnvPtr,
    buf: JObject,
    len_bytes: i32,
) -> Option<&'a [u8]> {
    if env.is_null() || (*env).is_null() || buf.is_null() || len_bytes <= 0 {
        return None;
    }
    let addr_fn_ptr = *(*env).add(JNI_VTABLE_GET_DIRECT_BUFFER_ADDRESS);
    let cap_fn_ptr = *(*env).add(JNI_VTABLE_GET_DIRECT_BUFFER_CAPACITY);
    if addr_fn_ptr.is_null() || cap_fn_ptr.is_null() {
        return None;
    }
    let get_addr: unsafe extern "C" fn(JniEnvPtr, JObject) -> *mut c_void =
        std::mem::transmute(addr_fn_ptr);
    let get_cap: unsafe extern "C" fn(JniEnvPtr, JObject) -> JLong =
        std::mem::transmute(cap_fn_ptr);

    let ptr = get_addr(env, buf) as *const u8;
    let cap = get_cap(env, buf);
    if ptr.is_null() || cap <= 0 {
        return None;
    }
    let safe_len = (len_bytes as usize).min(cap as usize);
    Some(std::slice::from_raw_parts(ptr, safe_len))
}

#[inline]
unsafe fn session_ref<'a>(handle: JLong) -> Option<&'a NativeRecordingSession> {
    if handle == 0 {
        None
    } else {
        Some(&*(handle as *const NativeRecordingSession))
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeStartSession(
    _env: JniEnvPtr,
    _cls: JClass,
    output_fd: JInt,
    width: JInt,
    height: JInt,
    fps: JInt,
    bitrate_bps: JInt,
    bitrate_mode_idx: JInt,
    codec_idx: JInt,
    audio_source_idx: JInt,
    audio_quality_idx: JInt,
    capture_mode_idx: JInt,
    source_width: JInt,
    source_height: JInt,
    crop_left: JInt,
    crop_top: JInt,
    crop_right: JInt,
    crop_bottom: JInt,
    audio_mix_balance_idx: JInt,
    hdr_enabled: JBoolean,
) -> JLong {
    let capture_mode = CaptureMode::from_index(capture_mode_idx);
    let cfg = EngineConfig {
        width: width.max(16) as u32,
        height: height.max(16) as u32,
        fps: fps.clamp(15, 240) as u32,
        bitrate_bps: bitrate_bps.max(0) as u32,
        bitrate_mode: BitrateMode::from_setting_index(bitrate_mode_idx),
        codec: VideoCodec::from_index(codec_idx),
        audio_source: AudioSource::from_index(audio_source_idx),
        audio_quality: AudioQuality::from_index(audio_quality_idx),
        audio_mix_balance: crate::audio_mixer::AudioMixBalance::from_index(audio_mix_balance_idx),
        hdr_enabled: hdr_enabled != 0,
        capture_mode,
        source_width: source_width.max(0) as u32,
        source_height: source_height.max(0) as u32,
    };

    let initial_crop = if capture_mode == CaptureMode::CustomArea
        && crop_right > crop_left
        && crop_bottom > crop_top
    {
        Some(PixelRect {
            left: crop_left.max(0) as u32,
            top: crop_top.max(0) as u32,
            right: crop_right.max(0) as u32,
            bottom: crop_bottom.max(0) as u32,
        })
    } else {
        None
    };

    match NativeRecordingSession::start(cfg, output_fd, initial_crop) {
        Ok(session) => {
            let boxed = Box::new(session);
            let ptr = Box::into_raw(boxed) as JLong;
            log_i!("JNI nativeStartSession ok (handle=0x{ptr:x})");
            ptr
        }
        Err(e) => {
            log_e!("JNI nativeStartSession failed: {e}");
            0
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeGetCaptureSurface(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JObject {
    let Some(session) = session_ref(handle) else {
        return ptr::null_mut();
    };
    session.capture_window().to_java_surface(env as *mut c_void)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeGetActiveCodecName(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JString {
    let Some(session) = session_ref(handle) else {
        return ptr::null_mut();
    };
    jni_new_string_utf(env, &session.active_video().codec_name)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeGetActiveParams(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JIntArray {
    let Some(session) = session_ref(handle) else {
        return ptr::null_mut();
    };
    let v = session.active_video();
    let params: [JInt; 8] = [
        v.width as JInt,
        v.height as JInt,
        v.fps as JInt,
        v.bitrate_bps as JInt,
        if v.is_software { 1 } else { 0 },
        v.codec_index(),
        v.bitrate_mode_setting_index(),
        session.active_audio_sample_rate() as JInt,
    ];
    jni_new_int_array(env, &params)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeGetActiveDurationMs(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JLong {
    session_ref(handle)
        .map(|s| s.active_duration_ms() as JLong)
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeRequestSyncFrame(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) {
    if let Some(session) = session_ref(handle) {
        session.request_sync_frame();
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeIsPaused(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JBoolean {
    if session_ref(handle).map_or(false, NativeRecordingSession::is_paused) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeIsMicMuted(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JBoolean {
    if session_ref(handle).map_or(true, NativeRecordingSession::is_mic_muted) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativePushSystemAudioPcm(
    env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    direct_buf: JObject,
    length_bytes: JInt,
) -> JInt {
    let Some(session) = session_ref(handle) else {
        return 0;
    };
    let Some(bytes) = jni_direct_buffer_slice(env, direct_buf, length_bytes) else {
        return 0;
    };
    session.push_system_audio_pcm_le(bytes) as JInt
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeUpdateCropRect(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    left: JInt,
    top: JInt,
    right: JInt,
    bottom: JInt,
) {
    if let Some(session) = session_ref(handle) {
        session.update_crop_rect(PixelRect {
            left: left.max(0) as u32,
            top: top.max(0) as u32,
            right: right.max(0) as u32,
            bottom: bottom.max(0) as u32,
        });
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeSetMicMuted(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    muted: JBoolean,
) {
    if let Some(session) = session_ref(handle) {
        session.set_mic_muted(muted != 0);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeSetAudioMixBalance(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    balance_idx: JInt,
) {
    if let Some(session) = session_ref(handle) {
        session.set_audio_mix_balance(balance_idx);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeSetVideoBitrate(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
    bitrate_bps: JInt,
) -> JBoolean {
    if bitrate_bps <= 0 {
        return 0;
    }
    session_ref(handle)
        .map(|s| u8::from(s.set_video_bitrate(bitrate_bps as u32)))
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativePause(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) {
    if let Some(session) = session_ref(handle) {
        session.pause();
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeResume(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) {
    if let Some(session) = session_ref(handle) {
        session.resume();
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeGetWrittenVideoFrames(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JLong {
    session_ref(handle)
        .map(|s| s.written_video_frames() as JLong)
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeStopAndDestroy(
    _env: JniEnvPtr,
    _cls: JClass,
    handle: JLong,
) -> JLong {
    if handle == 0 {
        return 0;
    }
    let mut session = Box::from_raw(handle as *mut NativeRecordingSession);
    let summary = session.stop();
    drop(session);
    if summary.fatal_error.is_some() || !summary.muxer_started {
        -1
    } else {
        summary.written_video_frames as JLong
    }
}

#[no_mangle]
pub extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeSampleGpuPercent(
    _env: JniEnvPtr,
    _cls: JClass,
) -> JInt {
    sample_gpu_percent().map(|v| v as JInt).unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeSampleStats(
    env: JniEnvPtr,
    _cls: JClass,
    session_handle: JLong,
) -> JIntArray {
    let session = session_ref(session_handle);
    let frames = session.map(NativeRecordingSession::written_video_frames);
    let bytes = session.map(NativeRecordingSession::written_bytes);
    let now_ms = monotonic_time_ms();
    let sample = match STATS_TRACKER.lock() {
        Ok(mut guard) => {
            let tracker = guard.get_or_insert_with(StatsTracker::new);
            tracker.sample_extended(frames, bytes, now_ms)
        }
        Err(_) => [-1, -1, -1, -1, -1],
    };
    jni_new_int_array(env, &sample)
}

#[no_mangle]
pub extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeResetStatsTracker(
    _env: JniEnvPtr,
    _cls: JClass,
) {
    if let Ok(mut guard) = STATS_TRACKER.lock() {
        if let Some(ref mut tracker) = *guard {
            tracker.reset();
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeFormatRecordingFilename(
    env: JniEnvPtr,
    _cls: JClass,
    raw_template: JString,
    timestamp: JString,
) -> JString {
    let tmpl = jni_get_string(env, raw_template).unwrap_or_default();
    let ts = jni_get_string(env, timestamp).unwrap_or_default();
    let name = format_recording_filename(&tmpl, &ts);
    jni_new_string_utf(env, &name)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeResolveResolution(
    env: JniEnvPtr,
    _cls: JClass,
    screen_w: JInt,
    screen_h: JInt,
    resolution_idx: JInt,
    is_landscape: JBoolean,
    width_alignment: JInt,
    height_alignment: JInt,
) -> JIntArray {
    let (w, h) = resolve_screen_shaped_dimensions(
        screen_w.max(0) as u32,
        screen_h.max(0) as u32,
        resolution_idx,
        is_landscape != 0,
        width_alignment.max(2) as u32,
        height_alignment.max(2) as u32,
    );
    jni_new_int_array(env, &[w as JInt, h as JInt])
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeResolveCropDimensions(
    env: JniEnvPtr,
    _cls: JClass,
    screen_w: JInt,
    screen_h: JInt,
    left: JFloat,
    top: JFloat,
    right: JFloat,
    bottom: JFloat,
    width_alignment: JInt,
    height_alignment: JInt,
) -> JIntArray {
    let rect = NormalizedRect {
        left,
        top,
        right,
        bottom,
    };
    let (w, h) = resolve_crop_dimensions(
        screen_w.max(1) as u32,
        screen_h.max(1) as u32,
        rect,
        width_alignment.max(2) as u32,
        height_alignment.max(2) as u32,
    );
    jni_new_int_array(env, &[w as JInt, h as JInt])
}

#[no_mangle]
pub extern "C" fn Java_com_zygisk_1enc_RecorderX_NativeRecordingEngine_nativeComputeDynamicBitrate(
    _env: JniEnvPtr,
    _cls: JClass,
    width: JInt,
    height: JInt,
    fps: JInt,
    codec_idx: JInt,
) -> JInt {
    compute_dynamic_bitrate(
        width.max(1) as u32,
        height.max(1) as u32,
        fps.max(1) as u32,
        VideoCodec::from_index(codec_idx),
    ) as JInt
}
