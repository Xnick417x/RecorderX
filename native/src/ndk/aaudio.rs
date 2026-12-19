//! Safe RAII wrapper around Android NDK `libaaudio.so` for low-latency native microphone capture.

use std::ffi::c_void;
use std::ptr;
use std::sync::OnceLock;

use crate::ndk::sys::DynLib;

#[repr(C)]
pub struct AAudioStreamBuilder {
    _private: [u8; 0],
}
#[repr(C)]
pub struct AAudioStream {
    _private: [u8; 0],
}

pub const AAUDIO_OK: i32 = 0;
pub const AAUDIO_DIRECTION_INPUT: i32 = 1;
pub const AAUDIO_FORMAT_PCM_I16: i32 = 1;
pub const AAUDIO_SHARING_MODE_SHARED: i32 = 1;
pub const AAUDIO_PERFORMANCE_MODE_LOW_LATENCY: i32 = 12;
pub const AAUDIO_INPUT_PRESET_CAMCORDER: i32 = 5;

pub struct AAudioApi {
    pub create_builder: unsafe extern "C" fn(*mut *mut AAudioStreamBuilder) -> i32,
    pub builder_delete: unsafe extern "C" fn(*mut AAudioStreamBuilder) -> i32,
    pub builder_set_direction: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_sample_rate: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_channel_count: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_format: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_sharing_mode: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_performance_mode: unsafe extern "C" fn(*mut AAudioStreamBuilder, i32),
    pub builder_set_input_preset: Option<unsafe extern "C" fn(*mut AAudioStreamBuilder, i32)>,
    pub builder_open_stream:
        unsafe extern "C" fn(*mut AAudioStreamBuilder, *mut *mut AAudioStream) -> i32,

    pub stream_request_start: unsafe extern "C" fn(*mut AAudioStream) -> i32,
    pub stream_request_stop: unsafe extern "C" fn(*mut AAudioStream) -> i32,
    pub stream_close: unsafe extern "C" fn(*mut AAudioStream) -> i32,
    pub stream_read: unsafe extern "C" fn(*mut AAudioStream, *mut c_void, i32, i64) -> i32,
    pub stream_get_sample_rate: unsafe extern "C" fn(*mut AAudioStream) -> i32,
    pub stream_get_channel_count: unsafe extern "C" fn(*mut AAudioStream) -> i32,
}

static AAUDIO_API: OnceLock<Result<AAudioApi, String>> = OnceLock::new();

pub fn aaudio_api() -> Result<&'static AAudioApi, String> {
    AAUDIO_API
        .get_or_init(|| {
            let lib = DynLib::open("libaaudio.so")?;
            unsafe {
                Ok(AAudioApi {
                    create_builder: lib.sym("AAudio_createStreamBuilder")?,
                    builder_delete: lib.sym("AAudioStreamBuilder_delete")?,
                    builder_set_direction: lib.sym("AAudioStreamBuilder_setDirection")?,
                    builder_set_sample_rate: lib.sym("AAudioStreamBuilder_setSampleRate")?,
                    builder_set_channel_count: lib.sym("AAudioStreamBuilder_setChannelCount")?,
                    builder_set_format: lib.sym("AAudioStreamBuilder_setFormat")?,
                    builder_set_sharing_mode: lib.sym("AAudioStreamBuilder_setSharingMode")?,
                    builder_set_performance_mode: lib.sym("AAudioStreamBuilder_setPerformanceMode")?,
                    builder_set_input_preset: lib.opt_sym("AAudioStreamBuilder_setInputPreset"),
                    builder_open_stream: lib.sym("AAudioStreamBuilder_openStream")?,
                    stream_request_start: lib.sym("AAudioStream_requestStart")?,
                    stream_request_stop: lib.sym("AAudioStream_requestStop")?,
                    stream_close: lib.sym("AAudioStream_close")?,
                    stream_read: lib.sym("AAudioStream_read")?,
                    stream_get_sample_rate: lib.sym("AAudioStream_getSampleRate")?,
                    stream_get_channel_count: lib.sym("AAudioStream_getChannelCount")?,
                })
            }
        })
        .as_ref()
        .map_err(Clone::clone)
}

/// Safe RAII wrapper around an `AAudioStream*` configured for 16-bit PCM microphone input.
pub struct AAudioInputStream {
    stream: *mut AAudioStream,
    api: &'static AAudioApi,
    sample_rate: u32,
    channels: u32,
}

unsafe impl Send for AAudioInputStream {}

impl AAudioInputStream {
    pub fn open_mic(requested_sample_rate: u32, requested_channels: u32) -> Result<Self, String> {
        let api = aaudio_api()?;
        let mut builder: *mut AAudioStreamBuilder = ptr::null_mut();
        let rc = unsafe { (api.create_builder)(&mut builder) };
        if rc != AAUDIO_OK || builder.is_null() {
            return Err(format!("AAudio_createStreamBuilder failed: {rc}"));
        }

        unsafe {
            (api.builder_set_direction)(builder, AAUDIO_DIRECTION_INPUT);
            (api.builder_set_sample_rate)(builder, requested_sample_rate as i32);
            (api.builder_set_channel_count)(builder, requested_channels as i32);
            (api.builder_set_format)(builder, AAUDIO_FORMAT_PCM_I16);
            (api.builder_set_sharing_mode)(builder, AAUDIO_SHARING_MODE_SHARED);
            (api.builder_set_performance_mode)(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
            if let Some(set_preset) = api.builder_set_input_preset {
                set_preset(builder, AAUDIO_INPUT_PRESET_CAMCORDER);
            }
        }

        let mut stream: *mut AAudioStream = ptr::null_mut();
        let open_rc = unsafe { (api.builder_open_stream)(builder, &mut stream) };
        unsafe {
            let _ = (api.builder_delete)(builder);
        }
        if open_rc != AAUDIO_OK || stream.is_null() {
            return Err(format!("AAudioStreamBuilder_openStream failed: {open_rc}"));
        }

        let actual_rate = unsafe { (api.stream_get_sample_rate)(stream) }.max(8_000) as u32;
        let actual_ch = unsafe { (api.stream_get_channel_count)(stream) }.max(1) as u32;
        Ok(Self {
            stream,
            api,
            sample_rate: actual_rate,
            channels: actual_ch,
        })
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn channels(&self) -> u32 {
        self.channels
    }

    pub fn start(&self) -> Result<(), String> {
        let rc = unsafe { (self.api.stream_request_start)(self.stream) };
        if rc != AAUDIO_OK {
            Err(format!("AAudioStream_requestStart failed: {rc}"))
        } else {
            Ok(())
        }
    }

    pub fn stop(&self) {
        if !self.stream.is_null() {
            unsafe {
                let _ = (self.api.stream_request_stop)(self.stream);
            }
        }
    }

    /// Reads stereo `i16` samples into `out_stereo`. Handles mono upmix and >2ch downmix
    /// in-place without extra allocations or buffer overruns.
    /// Returns number of stereo frames read, or negative AAudio error code.
    pub fn read_stereo_frames(&self, out_stereo: &mut [i16], timeout_ns: i64) -> Result<usize, i32> {
        let ch = self.channels.max(1) as usize;
        let max_frames = out_stereo.len() / ch.max(2);
        if max_frames == 0 {
            return Ok(0);
        }
        let frames = unsafe {
            (self.api.stream_read)(
                self.stream,
                out_stereo.as_mut_ptr() as *mut c_void,
                max_frames as i32,
                timeout_ns,
            )
        };
        if frames < 0 {
            return Err(frames);
        }
        let frames = (frames as usize).min(max_frames);
        if ch == 1 && frames > 0 {
            // In-place reverse expansion from mono [0..frames] to stereo [0..frames*2]
            for i in (0..frames).rev() {
                let s = out_stereo[i];
                out_stereo[i * 2] = s;
                out_stereo[i * 2 + 1] = s;
            }
        } else if ch > 2 && frames > 0 {
            // In-place forward compaction taking front L/R from multi-channel frames
            for i in 0..frames {
                out_stereo[i * 2] = out_stereo[i * ch];
                out_stereo[i * 2 + 1] = out_stereo[i * ch + 1];
            }
        }
        Ok(frames)
    }
}

impl Drop for AAudioInputStream {
    fn drop(&mut self) {
        if !self.stream.is_null() {
            unsafe {
                let _ = (self.api.stream_request_stop)(self.stream);
                let _ = (self.api.stream_close)(self.stream);
            }
            self.stream = ptr::null_mut();
        }
    }
}
