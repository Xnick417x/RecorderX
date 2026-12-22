//! Full native Android NDK recording session (`AMediaCodec` + `AMediaMuxer` + `AAudio` + Zero-EGL Crop).
//!
//! Replaces `RecordingSession.java` (3,044 lines) with a deterministic, leak-free Rust engine
//! driven by RAII wrappers, lock-free PCM ring buffers, and a bounded async muxer thread.

use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use crate::audio_mixer::{
    apply_mic_gain_and_gate_in_place, mix_i16_balanced_in_place, read_i16_le_bytes,
    write_i16_le_bytes, AudioMixBalance, SpscPcmRing, PCM_CHANNELS,
};
use crate::config::{
    build_encoder_fallback_ladder, AudioSource, BitrateMode, CaptureMode, EngineConfig, VideoCodec,
};
use crate::crop::PixelRect;
use crate::fmp4::{FileSink, FragmentedMp4Muxer};
use crate::muxer_queue::{
    EncodedSample, MuxerCoordinator, StartDecision, BUFFER_FLAG_CODEC_CONFIG,
    BUFFER_FLAG_END_OF_STREAM,
};
use crate::ndk::aaudio::AAudioInputStream;
use crate::ndk::image_reader::NativeCropPipeline;
use crate::ndk::media::{
    DequeueOutput, MediaCodec, MediaFormat, NativeWindow, AAC_OBJECT_LC, COLOR_FORMAT_SURFACE,
};
use crate::ndk::sys::{dup_fd, monotonic_time_ms, monotonic_time_us, OwnedFd};
use crate::stats::FrameCounter;
use crate::{log_e, log_i, log_w};

const EOS_DRAIN_TIMEOUT_MS: u64 = 2_000;
const AUDIO_CHUNK_FRAMES: usize = 1024;

#[derive(Debug, Clone)]
pub struct ActiveVideoParams {
    pub codec_name: String,
    pub mime: String,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_bps: u32,
    pub bitrate_mode: BitrateMode,
    pub is_software: bool,
}

impl ActiveVideoParams {
    pub fn codec_index(&self) -> i32 {
        match self.mime.as_str() {
            "video/hevc" => VideoCodec::Hevc as i32,
            "video/av01" => {
                if self.is_software {
                    VideoCodec::Av1Software as i32
                } else {
                    VideoCodec::Av1 as i32
                }
            }
            _ => VideoCodec::Avc as i32,
        }
    }

    pub fn bitrate_mode_setting_index(&self) -> i32 {
        match self.bitrate_mode {
            BitrateMode::Cbr => 1,
            BitrateMode::Vbr => 0,
        }
    }
}

#[derive(Debug, Clone)]
pub struct SessionSummary {
    pub active_video: ActiveVideoParams,
    pub written_video_frames: u64,
    pub written_audio_frames: u64,
    pub muxer_started: bool,
    pub fatal_error: Option<String>,
}

struct SharedState {
    muxer_lock: Mutex<MuxerState>,
    muxer_io: Mutex<Option<FragmentedMp4Muxer<FileSink>>>,
    muxer_cv: Condvar,

    video_w: u32,
    video_h: u32,
    video_fps: u32,

    running: AtomicBool,
    stopping: AtomicBool,
    paused: AtomicBool,
    mic_muted: AtomicBool,
    mix_balance: AtomicI32,

    video_frames: FrameCounter,
    audio_frames: AtomicU64,
    bytes_written: AtomicU64,

    system_pcm_ring: SpscPcmRing,
    system_pcm_push_lock: Mutex<()>,
}

struct MuxerState {
    coord: MuxerCoordinator,
    wait_start_ms: u64,
    pending_audio_format: Option<MediaFormat>,
    writer_stop_requested: bool,
    writer_failed: Option<String>,
}

pub struct NativeRecordingSession {
    shared: Arc<SharedState>,
    active_video: ActiveVideoParams,
    active_audio_sample_rate: u32,
    video_codec: Arc<MediaCodec>,
    capture_window: NativeWindow,
    crop_pipeline: Option<NativeCropPipeline>,
    _output_fd: OwnedFd,

    session_start_mono_us: i64,
    stopped_mono_us: AtomicU64,

    video_thread: Option<JoinHandle<()>>,
    audio_thread: Option<JoinHandle<()>>,
    muxer_thread: Option<JoinHandle<()>>,
    stopped: AtomicBool,
}

impl NativeRecordingSession {
    /// Starts a full native NDK recording session writing MP4 output to `output_fd`.
    ///
    /// Call `capture_window()` to obtain the `ANativeWindow` (or Java `Surface`) that
    /// `MediaProjection.createVirtualDisplay` should render into.
    pub fn start(
        config: EngineConfig,
        output_fd: i32,
        initial_crop: Option<PixelRect>,
    ) -> Result<Self, String> {
        let owned_fd = dup_fd(output_fd)?;
        let muxer = FragmentedMp4Muxer::new_mp4(owned_fd.as_raw())?;

        // 1. Setup hardware-first video encoder with RecorderX fallback ladder
        let (video_codec, encoder_window, active_video) = setup_video_encoder(&config)?;
        log_i!(
            "Video encoder ready: {} ({}) {}x{}@{}fps {}bps sw={}",
            active_video.codec_name,
            active_video.mime,
            active_video.width,
            active_video.height,
            active_video.fps,
            active_video.bitrate_bps,
            active_video.is_software
        );

        // 2. Route capture surface (Zero-EGL direct surface for FULL/APP, native crop for AREA)
        let (crop_pipeline, capture_window) = if config.capture_mode == CaptureMode::CustomArea {
            let src_w = if config.source_width > 0 {
                config.source_width
            } else {
                active_video.width
            };
            let src_h = if config.source_height > 0 {
                config.source_height
            } else {
                active_video.height
            };
            let rect = initial_crop.unwrap_or(PixelRect {
                left: 0,
                top: 0,
                right: active_video.width.min(src_w),
                bottom: active_video.height.min(src_h),
            });
            let (pipe, reader_win) = NativeCropPipeline::start(
                src_w,
                src_h,
                active_video.width,
                active_video.height,
                rect,
                encoder_window,
            )?;
            (Some(pipe), reader_win)
        } else {
            (None, encoder_window)
        };

        // 3. Setup optional audio encoder + AAudio mic capture
        let audio_setup = if config.audio_source.is_enabled() {
            match setup_audio_pipeline(&config) {
                Ok(pipeline) => Some(pipeline),
                Err(err) => {
                    log_w!("Audio init failed, continuing video-only: {err}");
                    None
                }
            }
        } else {
            None
        };
        let expect_audio = audio_setup.is_some();
        let active_audio_sample_rate = audio_setup
            .as_ref()
            .map(|a| a.sample_rate)
            .unwrap_or(0);
        let default_mic_muted = match audio_setup.as_ref() {
            Some(a) => a.mic_stream.is_none(),
            None => true,
        };
        let session_start_mono_us = monotonic_time_us();
        let shared = Arc::new(SharedState {
            muxer_lock: Mutex::new(MuxerState {
                coord: MuxerCoordinator::new(expect_audio),
                wait_start_ms: monotonic_time_ms(),
                pending_audio_format: None,
                writer_stop_requested: false,
                writer_failed: None,
            }),
            muxer_io: Mutex::new(Some(muxer)),
            muxer_cv: Condvar::new(),
            video_w: active_video.width,
            video_h: active_video.height,
            video_fps: active_video.fps,
            running: AtomicBool::new(true),
            stopping: AtomicBool::new(false),
            paused: AtomicBool::new(false),
            mic_muted: AtomicBool::new(default_mic_muted),
            mix_balance: AtomicI32::new(config.audio_mix_balance as i32),
            video_frames: FrameCounter::new(),
            audio_frames: AtomicU64::new(0),
            bytes_written: AtomicU64::new(0),
            system_pcm_ring: SpscPcmRing::with_capacity_samples(32_768),
            system_pcm_push_lock: Mutex::new(()),
        });

        let video_codec = Arc::new(video_codec);

        // 4. Spawn dedicated async muxer writer thread
        let muxer_thread = {
            let shared = Arc::clone(&shared);
            thread::Builder::new()
                .name("rx-muxer".into())
                .spawn(move || run_muxer_writer_loop(shared))
                .map_err(|e| format!("spawn muxer thread failed: {e}"))?
        };

        // 5. Spawn video encoder drain thread
        let video_thread = {
            let shared = Arc::clone(&shared);
            let codec = Arc::clone(&video_codec);
            thread::Builder::new()
                .name("rx-video".into())
                .spawn(move || run_video_drain_loop(shared, codec))
                .map_err(|e| format!("spawn video thread failed: {e}"))?
        };

        // 6. Spawn audio capture/mix/encode thread if enabled
        let audio_thread = if let Some(audio) = audio_setup {
            let shared = Arc::clone(&shared);
            let vcodec = Arc::clone(&video_codec);
            Some(
                thread::Builder::new()
                    .name("rx-audio".into())
                    .spawn(move || run_audio_loop(shared, vcodec, audio))
                    .map_err(|e| format!("spawn audio thread failed: {e}"))?,
            )
        } else {
            None
        };

        Ok(Self {
            shared,
            active_video,
            active_audio_sample_rate,
            video_codec,
            capture_window,
            crop_pipeline,
            _output_fd: owned_fd,
            session_start_mono_us,
            stopped_mono_us: AtomicU64::new(0),
            video_thread: Some(video_thread),
            audio_thread,
            muxer_thread: Some(muxer_thread),
            stopped: AtomicBool::new(false),
        })
    }

    pub fn active_video(&self) -> &ActiveVideoParams {
        &self.active_video
    }

    pub fn active_audio_sample_rate(&self) -> u32 {
        self.active_audio_sample_rate
    }

    pub fn is_paused(&self) -> bool {
        self.shared.paused.load(Ordering::Acquire)
    }

    pub fn request_sync_frame(&self) {
        if self.shared.running.load(Ordering::Acquire) {
            self.video_codec.request_sync_frame();
        }
    }

    /// Returns elapsed active recording duration in milliseconds excluding all pause windows.
    pub fn active_duration_ms(&self) -> u64 {
        let stopped_us = self.stopped_mono_us.load(Ordering::Acquire) as i64;
        let now_us = if stopped_us > 0 {
            stopped_us
        } else {
            monotonic_time_us()
        };
        let paused_us = self
            .shared
            .muxer_lock
            .lock()
            .map(|st| st.coord.timeline.pauses.total_paused_us(now_us))
            .unwrap_or(0);
        let active_us = now_us
            .saturating_sub(self.session_start_mono_us)
            .saturating_sub(paused_us)
            .max(0);
        (active_us / 1_000) as u64
    }

    /// Returns the input `NativeWindow` that the screen producer (`VirtualDisplay` or test renderer) draws to.
    pub fn capture_window(&self) -> &NativeWindow {
        &self.capture_window
    }

    /// Live-updates the custom crop rectangle while recording (`AREA` mode `MOVE AREA` pill).
    pub fn update_crop_rect(&self, rect: PixelRect) {
        if let Some(ref pipe) = self.crop_pipeline {
            pipe.update_crop_rect(rect);
        }
    }

    pub fn set_mic_muted(&self, muted: bool) {
        self.shared.mic_muted.store(muted, Ordering::Release);
    }

    pub fn is_mic_muted(&self) -> bool {
        self.shared.mic_muted.load(Ordering::Acquire)
    }

    pub fn pause(&self) {
        if !self.shared.running.load(Ordering::Acquire) {
            return;
        }
        if !self.shared.paused.swap(true, Ordering::AcqRel) {
            let now = monotonic_time_us();
            if let Ok(mut st) = self.shared.muxer_lock.lock() {
                st.coord.timeline.pauses.begin_pause(now);
            }
            self.video_codec.set_suspended(true);
        }
    }

    pub fn resume(&self) {
        if self.shared.paused.swap(false, Ordering::AcqRel) {
            let now = monotonic_time_us();
            if let Ok(mut st) = self.shared.muxer_lock.lock() {
                st.coord.timeline.pauses.end_pause(now);
            }
            self.video_codec.set_suspended(false);
            self.video_codec.request_sync_frame();
        }
    }

    /// Pushes little-endian 16-bit stereo System Audio PCM bytes from Java `AudioRecord`
    /// (`AudioPlaybackCaptureConfiguration`) into the lock-free ring buffer.
    pub fn push_system_audio_pcm_le(&self, pcm_bytes: &[u8]) -> usize {
        if !self.shared.running.load(Ordering::Acquire) || pcm_bytes.is_empty() {
            return 0;
        }
        let _guard = match self.shared.system_pcm_push_lock.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        let mut scratch = [0i16; 2048];
        let mut offset = 0usize;
        let mut total_samples = 0usize;
        while offset + 2 <= pcm_bytes.len() {
            let n = read_i16_le_bytes(&pcm_bytes[offset..], &mut scratch);
            if n == 0 {
                break;
            }
            // SAFETY: `system_pcm_push_lock` serializes all producers on `system_pcm_ring`.
            let written = unsafe { self.shared.system_pcm_ring.push_samples(&scratch[..n]) };
            total_samples += written;
            offset += n * 2;
            if written < n {
                break; // Ring full — drop excess rather than blocking Java AudioRecord thread
            }
        }
        total_samples
    }

    pub fn written_video_frames(&self) -> u64 {
        self.shared.video_frames.total_frames()
    }

    pub fn written_audio_frames(&self) -> u64 {
        self.shared.audio_frames.load(Ordering::Relaxed)
    }

    pub fn written_bytes(&self) -> u64 {
        self.shared.bytes_written.load(Ordering::Relaxed)
    }

    pub fn set_audio_mix_balance(&self, balance_idx: i32) {
        self.shared
            .mix_balance
            .store(AudioMixBalance::from_index(balance_idx) as i32, Ordering::Release);
    }

    pub fn set_video_bitrate(&self, bitrate_bps: u32) -> bool {
        if !self.shared.running.load(Ordering::Acquire) {
            return false;
        }
        let clamped = bitrate_bps.clamp(500_000, 100_000_000) as i32;
        self.video_codec.set_video_bitrate(clamped)
    }

    /// Gracefully drains EOS, finalizes the MP4 `moov` atom, and joins all worker threads.
    pub fn stop(&mut self) -> SessionSummary {
        if self.stopped.swap(true, Ordering::AcqRel) {
            return self.build_summary();
        }

        // End any open pause cleanly before EOS
        let stop_now = monotonic_time_us();
        self.stopped_mono_us
            .store(stop_now.max(1) as u64, Ordering::Release);
        if self.shared.paused.swap(false, Ordering::AcqRel) {
            if let Ok(mut st) = self.shared.muxer_lock.lock() {
                st.coord.timeline.pauses.end_pause(stop_now);
            }
            self.video_codec.set_suspended(false);
        }

        // Stop crop feeder first so no new frames enter the video encoder
        self.crop_pipeline = None;

        // Transition into stopping phase
        self.shared.stopping.store(true, Ordering::Release);
        self.shared.running.store(false, Ordering::Release);
        self.shared.muxer_cv.notify_all();

        // Signal end-of-stream to surface video encoder
        if let Err(e) = self.video_codec.signal_end_of_input_stream() {
            log_w!("signalEndOfInputStream warning: {e}");
        }

        // Join video and audio producer threads first
        if let Some(h) = self.video_thread.take() {
            let _ = h.join();
        }
        if let Some(h) = self.audio_thread.take() {
            let _ = h.join();
        }

        // Now ask muxer writer to flush remaining samples and finalize MP4
        {
            if let Ok(mut st) = self.shared.muxer_lock.lock() {
                // If muxer hadn't started yet because audio never arrived, start & flush video now
                if !st.coord.muxer_started && st.coord.video_track_index.is_some() {
                    let _ = try_start_muxer_locked(&self.shared, &mut st, true);
                }
                st.writer_stop_requested = true;
                self.shared.muxer_cv.notify_all();
            }
        }

        if let Some(h) = self.muxer_thread.take() {
            let _ = h.join();
        }

        // Map the stop time onto the file's clock (pauses removed) for the last video frame
        let end_pts_us = self.shared.muxer_lock.lock().ok().and_then(|mut st| {
            st.coord
                .muxer_started
                .then(|| st.coord.timeline.finalize_muxer_pts(stop_now, true))
        });

        // Explicitly stop and drop fMP4 muxer so final fragment & mfra index are synced
        if let Ok(mut io) = self.shared.muxer_io.lock() {
            if let Some(mut muxer) = io.take() {
                if let Err(e) = muxer.stop_at(end_pts_us) {
                    log_w!("fMP4 stop warning: {e}");
                } else {
                    log_i!("fMP4 finalized cleanly ({} fragments)", muxer.flushed_fragments());
                }
                drop(muxer);
            }
        }

        self.build_summary()
    }

    fn build_summary(&self) -> SessionSummary {
        let (muxer_started, fatal_error) = self
            .shared
            .muxer_lock
            .lock()
            .map(|st| (st.coord.muxer_started, st.writer_failed.clone()))
            .unwrap_or((false, Some("muxer lock poisoned".into())));
        SessionSummary {
            active_video: self.active_video.clone(),
            written_video_frames: self.written_video_frames(),
            written_audio_frames: self.written_audio_frames(),
            muxer_started,
            fatal_error,
        }
    }
}

impl Drop for NativeRecordingSession {
    fn drop(&mut self) {
        if !self.stopped.load(Ordering::Acquire) {
            let _ = self.stop();
        }
    }
}

// ============================================================================
// Video Encoder Setup & Drain Loop
// ============================================================================

fn setup_video_encoder(
    cfg: &EngineConfig,
) -> Result<(MediaCodec, NativeWindow, ActiveVideoParams), String> {
    let ladder = build_encoder_fallback_ladder(cfg);
    let mut last_err = String::from("no video encoder candidates");

    for attempt in ladder {
        // Try 10-bit color (Main10/Profile2, BT.709) first when requested on HEVC/AV1, falling back cleanly to 8-bit
        let want_hdr = cfg.hdr_enabled
            && !attempt.is_software
            && (attempt.mime == "video/hevc" || attempt.mime == "video/av01");
        let hint_sets: &[(bool, bool, bool)] = if want_hdr {
            &[
                (true, true, true),
                (true, false, true),
                (true, true, false),
                (true, false, false),
                (false, false, false),
            ]
        } else if attempt.is_software {
            &[(true, false, false), (false, false, false)]
        } else {
            &[(true, true, false), (true, false, false), (false, false, false)]
        };

        for &(rt_priority, operating_rate, try_hdr) in hint_sets {
            let mut codec = match attempt.codec_name {
                Some(name) => match MediaCodec::create_by_name(name) {
                    Ok(c) => c,
                    Err(e) => {
                        last_err = e;
                        break;
                    }
                },
                None => match MediaCodec::create_encoder_by_type(attempt.mime) {
                    Ok(c) => c,
                    Err(e) => {
                        last_err = e;
                        break;
                    }
                },
            };

            let mut fmt = match MediaFormat::new() {
                Ok(f) => f,
                Err(e) => {
                    last_err = e;
                    continue;
                }
            };
            fmt.set_string("mime", attempt.mime);
            fmt.set_i32("width", attempt.width as i32);
            fmt.set_i32("height", attempt.height as i32);
            fmt.set_i32("color-format", COLOR_FORMAT_SURFACE);
            fmt.set_i32("bitrate", attempt.bitrate_bps as i32);
            fmt.set_i32("frame-rate", attempt.fps as i32);
            fmt.set_f32("max-fps-to-encoder", attempt.fps as f32);
            fmt.set_i32("i-frame-interval", 2);
            fmt.set_i64(
                "repeat-previous-frame-after",
                (1_000_000_i64 / (attempt.fps.max(1) as i64)).min(100_000),
            );
            fmt.set_i32("bitrate-mode", attempt.bitrate_mode as i32);
            if rt_priority {
                fmt.set_i32("priority", 0);
                // VirtualDisplay renders sRGB/BT.709; set explicit BT.709 limited-range color
                // aspects on primary attempts so Qualcomm/vendor encoders don't default to BT.601
                // PAL or mis-tag sRGB pixels as BT.2020+HLG.
                fmt.set_i32("color-standard", 1); // COLOR_STANDARD_BT709
                fmt.set_i32("color-transfer", 3); // COLOR_TRANSFER_SDR_VIDEO (BT.709)
                fmt.set_i32("color-range", 2); // COLOR_RANGE_LIMITED
            }
            if operating_rate {
                fmt.set_f32("operating-rate", attempt.fps as f32);
            }
            if try_hdr {
                fmt.set_i32("profile", 2); // HEVCProfileMain10 / AV1ProfileMain10
            }

            if let Err(e) = codec.configure_encoder(&fmt) {
                last_err = format!("{} {}x{}@{}: {e}", attempt.mime, attempt.width, attempt.height, attempt.fps);
                continue;
            }
            let surface = match codec.create_input_surface() {
                Ok(s) => s,
                Err(e) => {
                    last_err = e;
                    continue;
                }
            };
            if let Err(e) = codec.start() {
                last_err = e;
                continue;
            }

            let codec_name = codec.name();
            let params = ActiveVideoParams {
                codec_name,
                mime: attempt.mime.to_string(),
                width: attempt.width,
                height: attempt.height,
                fps: attempt.fps,
                bitrate_bps: attempt.bitrate_bps,
                bitrate_mode: attempt.bitrate_mode,
                is_software: attempt.is_software,
            };
            return Ok((codec, surface, params));
        }
    }

    Err(format!("Failed to initialize any video encoder: {last_err}"))
}

fn run_video_drain_loop(shared: Arc<SharedState>, codec: Arc<MediaCodec>) {
    let mut eos_deadline_ms: Option<u64> = None;

    loop {
        if shared.stopping.load(Ordering::Acquire) && eos_deadline_ms.is_none() {
            eos_deadline_ms = Some(monotonic_time_ms() + EOS_DRAIN_TIMEOUT_MS);
        }
        if let Some(deadline) = eos_deadline_ms {
            if monotonic_time_ms() >= deadline {
                log_w!("Video EOS drain timed out after {EOS_DRAIN_TIMEOUT_MS}ms");
                break;
            }
        }

        match codec.dequeue_output_buffer(10_000) {
            DequeueOutput::TryAgainLater | DequeueOutput::OutputBuffersChanged => {
                // Check if muxer audio wait timeout elapsed while waiting for frames
                let need_sync = {
                    if let Ok(mut st) = shared.muxer_lock.lock() {
                        if st.writer_failed.is_some() {
                            break;
                        }
                        try_start_muxer_locked(&shared, &mut st, false)
                    } else {
                        false
                    }
                };
                if need_sync {
                    codec.request_sync_frame();
                }
            }
            DequeueOutput::OutputFormatChanged(fmt) => {
                let need_sync = {
                    if let Ok(mut st) = shared.muxer_lock.lock() {
                        if st.coord.video_track_index.is_none() {
                            let add_res = fmt
                                .to_fmp4_track_config(
                                    shared.video_w,
                                    shared.video_h,
                                    shared.video_fps,
                                )
                                .and_then(|cfg| {
                                    shared
                                        .muxer_io
                                        .lock()
                                        .map_err(|_| "muxer io lock poisoned".to_string())
                                        .and_then(|mut io| {
                                            io.as_mut()
                                                .ok_or_else(|| "fMP4 muxer closed".to_string())
                                                .and_then(|m| m.add_track_config(cfg))
                                        })
                                });
                            match add_res {
                                Ok(track) => {
                                    log_i!("Added fMP4 video track #{track}: {}", fmt.describe());
                                    st.coord.video_track_index = Some(track);
                                    try_add_pending_audio_track_locked(&shared, &mut st);
                                    try_start_muxer_locked(&shared, &mut st, false)
                                }
                                Err(e) => {
                                    log_e!("add_track(video) failed: {e}");
                                    st.writer_failed = Some(e);
                                    shared.muxer_cv.notify_all();
                                    break;
                                }
                            }
                        } else {
                            false
                        }
                    } else {
                        break;
                    }
                };
                if need_sync {
                    codec.request_sync_frame();
                }
            }
            DequeueOutput::Buffer { index, info } => {
                let is_eos = (info.flags & BUFFER_FLAG_END_OF_STREAM) != 0;
                let is_csd = (info.flags & BUFFER_FLAG_CODEC_CONFIG) != 0;

                let payload = codec.read_and_release_output_buffer(index, &info);
                if let Ok(data) = payload {
                    if !is_csd && !data.is_empty() {
                        let now_mono = monotonic_time_us();
                        let need_sync = submit_encoded_sample(
                            &shared,
                            true,
                            data,
                            info.presentation_time_us,
                            now_mono,
                            info.flags,
                        );
                        if need_sync {
                            codec.request_sync_frame();
                        }
                    }
                }
                if is_eos {
                    break;
                }
            }
            DequeueOutput::Error(code) => {
                log_e!("Video dequeue_output_buffer error: {code}");
                if shared.stopping.load(Ordering::Acquire) {
                    break;
                }
                thread::sleep(Duration::from_millis(5));
            }
        }
    }
}

// ============================================================================
// Audio Pipeline (AAudio Mic + Lock-Free System Ring + AAC AMediaCodec)
// ============================================================================

struct AudioPipeline {
    source: AudioSource,
    encoder: MediaCodec,
    mic_stream: Option<AAudioInputStream>,
    sample_rate: u32,
}

fn setup_audio_pipeline(cfg: &EngineConfig) -> Result<AudioPipeline, String> {
    let bitrate = cfg.audio_quality.target_bitrate_bps();
    let mut last_err = String::from("no audio sample rates succeeded");

    for &rate in cfg.audio_quality.candidate_sample_rates() {
        let mut mic_stream = if cfg.audio_source.uses_mic() {
            match AAudioInputStream::open_mic(rate, PCM_CHANNELS as u32) {
                Ok(s) => Some(s),
                Err(e) => {
                    if cfg.audio_source == AudioSource::Mic {
                        last_err = e;
                        continue;
                    }
                    log_w!("Secondary AAudio mic failed at {rate}Hz ({e}); continuing System-only");
                    None
                }
            }
        } else {
            None
        };

        let active_rate = mic_stream
            .as_ref()
            .map(AAudioInputStream::sample_rate)
            .unwrap_or(rate);

        let mut enc = match MediaCodec::create_encoder_by_type("audio/mp4a-latm") {
            Ok(c) => c,
            Err(e) => {
                last_err = e;
                continue;
            }
        };

        let mut fmt = MediaFormat::new()?;
        fmt.set_string("mime", "audio/mp4a-latm");
        fmt.set_i32("sample-rate", active_rate as i32);
        fmt.set_i32("channel-count", PCM_CHANNELS as i32);
        fmt.set_i32("bitrate", bitrate as i32);
        fmt.set_i32("aac-profile", AAC_OBJECT_LC);
        fmt.set_i32("max-input-size", (AUDIO_CHUNK_FRAMES * PCM_CHANNELS * 2 * 2) as i32);

        if let Err(e) = enc.configure_encoder(&fmt) {
            last_err = e;
            continue;
        }
        if let Err(e) = enc.start() {
            last_err = e;
            continue;
        }
        if let Some(ref mic) = mic_stream {
            if let Err(e) = mic.start() {
                if cfg.audio_source == AudioSource::Mic {
                    last_err = e;
                    continue;
                }
                log_w!("AAudio mic start failed ({e}); continuing without mic");
                mic_stream = None;
            }
        }

        log_i!("Audio encoder ready: AAC-LC {active_rate}Hz stereo {bitrate}bps");
        return Ok(AudioPipeline {
            source: cfg.audio_source,
            encoder: enc,
            mic_stream,
            sample_rate: active_rate,
        });
    }

    Err(last_err)
}

fn run_audio_loop(
    shared: Arc<SharedState>,
    video_codec: Arc<MediaCodec>,
    mut audio: AudioPipeline,
) {
    let mut primary_pcm = vec![0i16; AUDIO_CHUNK_FRAMES * PCM_CHANNELS];
    let mut mic_pcm = vec![0i16; AUDIO_CHUNK_FRAMES * PCM_CHANNELS];
    let mut byte_buf = vec![0u8; AUDIO_CHUNK_FRAMES * PCM_CHANNELS * 2];
    let chunk_duration_us =
        ((AUDIO_CHUNK_FRAMES as i64) * 1_000_000) / (audio.sample_rate.max(1) as i64);
    let mut next_input_pts_us: Option<i64> = None;
    let mut mic_retry_after_ms: u64 = 0;

    while shared.running.load(Ordering::Acquire) {
        // Dynamically open/close secondary AAudio mic in System/SystemAndMic modes so Android's
        // green mic privacy indicator tracks live mute/unmute state accurately.
        if matches!(audio.source, AudioSource::System | AudioSource::SystemAndMic) {
            let muted = shared.mic_muted.load(Ordering::Acquire);
            if muted {
                if let Some(mic) = audio.mic_stream.take() {
                    mic.stop();
                    drop(mic);
                    log_i!("Mic muted: closed secondary AAudio stream");
                }
                mic_retry_after_ms = 0;
            } else if audio.mic_stream.is_none() && !shared.paused.load(Ordering::Acquire) {
                let now_ms = monotonic_time_ms();
                if now_ms >= mic_retry_after_ms {
                    match AAudioInputStream::open_mic(audio.sample_rate, PCM_CHANNELS as u32) {
                        Ok(mic) => match mic.start() {
                            Ok(()) => {
                                log_i!(
                                    "Mic unmuted: opened secondary AAudio stream ({}Hz)",
                                    mic.sample_rate()
                                );
                                audio.mic_stream = Some(mic);
                            }
                            Err(e) => {
                                log_w!("Lazy AAudio mic start failed: {e}");
                                mic_retry_after_ms = now_ms + 1_000;
                            }
                        },
                        Err(e) => {
                            log_w!("Lazy AAudio mic open failed: {e}");
                            mic_retry_after_ms = now_ms + 1_000;
                        }
                    }
                }
            }
        }

        let frames_read = match audio.source {
            AudioSource::Mic => {
                if let Some(ref mic) = audio.mic_stream {
                    match mic.read_stereo_frames(&mut primary_pcm, 20_000_000) {
                        Ok(n) if n > 0 => {
                            let slice = &mut primary_pcm[..n * PCM_CHANNELS];
                            if shared.mic_muted.load(Ordering::Acquire) {
                                slice.fill(0);
                            } else {
                                let bal = AudioMixBalance::from_index(
                                    shared.mix_balance.load(Ordering::Acquire),
                                );
                                apply_mic_gain_and_gate_in_place(slice, bal);
                            }
                            n
                        }
                        Ok(_) => continue,
                        Err(e) => {
                            log_w!("AAudio read error: {e}");
                            break;
                        }
                    }
                } else {
                    break;
                }
            }
            AudioSource::System | AudioSource::SystemAndMic => {
                // SAFETY: `run_audio_loop` is the sole consumer of `system_pcm_ring`.
                let samples = unsafe { shared.system_pcm_ring.pop_samples(&mut primary_pcm) };
                let sys_frames = samples / PCM_CHANNELS;

                if let Some(ref mic) = audio.mic_stream {
                    let target_samples = if sys_frames > 0 {
                        sys_frames * PCM_CHANNELS
                    } else {
                        AUDIO_CHUNK_FRAMES * PCM_CHANNELS
                    };
                    let read_res = mic.read_stereo_frames(&mut mic_pcm[..target_samples], 15_000_000);
                    match read_res {
                        Ok(mframes) => {
                            let muted = shared.mic_muted.load(Ordering::Acquire);
                            let bal = AudioMixBalance::from_index(
                                shared.mix_balance.load(Ordering::Acquire),
                            );
                            if sys_frames > 0 {
                                mix_i16_balanced_in_place(
                                    &mut primary_pcm[..sys_frames * PCM_CHANNELS],
                                    &mic_pcm[..mframes * PCM_CHANNELS],
                                    muted,
                                    bal,
                                );
                                sys_frames
                            } else if !muted && mframes > 0 {
                                let out_slice = &mut primary_pcm[..mframes * PCM_CHANNELS];
                                out_slice.copy_from_slice(&mic_pcm[..mframes * PCM_CHANNELS]);
                                apply_mic_gain_and_gate_in_place(out_slice, bal);
                                mframes
                            } else {
                                0
                            }
                        }
                        Err(e) => {
                            log_w!("Secondary AAudio mic read error ({e}); reopening on retry");
                            audio.mic_stream = None;
                            mic_retry_after_ms = monotonic_time_ms() + 500;
                            sys_frames
                        }
                    }
                } else if sys_frames > 0 {
                    sys_frames
                } else {
                    thread::sleep(Duration::from_millis(5));
                    0
                }
            }
            AudioSource::None => break,
        };

        if frames_read == 0 {
            drain_audio_outputs(&shared, &video_codec, &audio.encoder, false);
            continue;
        }

        if shared.paused.load(Ordering::Acquire) {
            next_input_pts_us = None;
            drain_audio_outputs(&shared, &video_codec, &audio.encoder, false);
            continue;
        }

        let sample_count = frames_read * PCM_CHANNELS;
        let bytes_written = write_i16_le_bytes(&primary_pcm[..sample_count], &mut byte_buf);
        let now_mono = monotonic_time_us();
        let pts = match next_input_pts_us {
            Some(prev) if (now_mono - prev).abs() < 200_000 => prev,
            _ => now_mono,
        };
        next_input_pts_us = Some(pts + chunk_duration_us.max(1));

        if let Some(in_idx) = audio.encoder.dequeue_input_buffer(10_000) {
            let _ = audio
                .encoder
                .queue_input_bytes(in_idx, &byte_buf[..bytes_written], pts.max(0) as u64, 0);
        }

        drain_audio_outputs(&shared, &video_codec, &audio.encoder, false);
    }

    // Stop mic and queue AAC EOS
    if let Some(ref mic) = audio.mic_stream {
        mic.stop();
    }
    if let Some(in_idx) = audio.encoder.dequeue_input_buffer(50_000) {
        let eos_pts = next_input_pts_us.unwrap_or_else(monotonic_time_us).max(0) as u64;
        let _ = audio
            .encoder
            .queue_input_bytes(in_idx, &[], eos_pts, BUFFER_FLAG_END_OF_STREAM);
    }
    drain_audio_outputs(&shared, &video_codec, &audio.encoder, true);

    // If audio never registered a track before exiting, unblock muxer start immediately
    let need_sync = {
        if let Ok(mut st) = shared.muxer_lock.lock() {
            if st.coord.audio_track_index.is_none() {
                st.coord.audio_abandoned = true;
                try_start_muxer_locked(&shared, &mut st, false)
            } else {
                false
            }
        } else {
            false
        }
    };
    if need_sync {
        video_codec.request_sync_frame();
    }
}

fn drain_audio_outputs(
    shared: &Arc<SharedState>,
    video_codec: &Arc<MediaCodec>,
    audio_enc: &MediaCodec,
    drain_until_eos: bool,
) {
    let deadline_ms = monotonic_time_ms() + 1_000;
    loop {
        if drain_until_eos && monotonic_time_ms() >= deadline_ms {
            break;
        }
        let timeout_us = if drain_until_eos { 10_000 } else { 0 };
        match audio_enc.dequeue_output_buffer(timeout_us) {
            DequeueOutput::TryAgainLater | DequeueOutput::OutputBuffersChanged => {
                if !drain_until_eos {
                    break;
                }
            }
            DequeueOutput::OutputFormatChanged(fmt) => {
                let need_sync = {
                    if let Ok(mut st) = shared.muxer_lock.lock() {
                        if !st.coord.muxer_started
                            && st.coord.audio_track_index.is_none()
                            && !st.coord.audio_abandoned
                        {
                            st.pending_audio_format = Some(fmt);
                            try_add_pending_audio_track_locked(shared, &mut st);
                            try_start_muxer_locked(shared, &mut st, false)
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                };
                if need_sync {
                    video_codec.request_sync_frame();
                }
            }
            DequeueOutput::Buffer { index, info } => {
                let is_eos = (info.flags & BUFFER_FLAG_END_OF_STREAM) != 0;
                let is_csd = (info.flags & BUFFER_FLAG_CODEC_CONFIG) != 0;
                if let Ok(data) = audio_enc.read_and_release_output_buffer(index, &info) {
                    if !is_csd && !data.is_empty() {
                        let now_mono = monotonic_time_us();
                        let need_sync = submit_encoded_sample(
                            shared,
                            false,
                            data,
                            info.presentation_time_us,
                            now_mono,
                            info.flags,
                        );
                        if need_sync {
                            video_codec.request_sync_frame();
                        }
                    }
                }
                if is_eos {
                    break;
                }
            }
            DequeueOutput::Error(code) => {
                log_e!("audio dequeue_output_buffer error: {code}");
                break;
            }
        }
    }
}

// ============================================================================
// Shared Muxer Coordination & Writer Thread
// ============================================================================

fn try_add_pending_audio_track_locked(shared: &SharedState, st: &mut MuxerState) {
    if st.coord.muxer_started
        || st.coord.audio_abandoned
        || st.coord.audio_track_index.is_some()
    {
        return;
    }
    if let Some(audio_fmt) = st.pending_audio_format.take() {
        let add_res = audio_fmt.to_fmp4_track_config(0, 0, 0).and_then(|cfg| {
            shared
                .muxer_io
                .lock()
                .map_err(|_| "muxer io lock poisoned".to_string())
                .and_then(|mut io| {
                    io.as_mut()
                        .ok_or_else(|| "fMP4 muxer closed".to_string())
                        .and_then(|m| m.add_track_config(cfg))
                })
        });
        match add_res {
            Ok(track) => {
                log_i!("Added fMP4 audio track #{track}: {}", audio_fmt.describe());
                st.coord.audio_track_index = Some(track);
            }
            Err(e) => {
                log_w!("add_track(audio) failed, abandoning audio: {e}");
                st.coord.audio_abandoned = true;
            }
        }
    }
}

fn try_start_muxer_locked(shared: &SharedState, st: &mut MuxerState, force: bool) -> bool {
    if st.coord.muxer_started || st.coord.video_track_index.is_none() || st.writer_failed.is_some()
    {
        return false;
    }
    let elapsed = monotonic_time_ms().saturating_sub(st.wait_start_ms);
    if !force && !st.coord.can_start_muxer(elapsed) {
        return false;
    }
    let start_res = shared
        .muxer_io
        .lock()
        .ok()
        .and_then(|mut io| io.as_mut().map(FragmentedMp4Muxer::start));
    match start_res {
        Some(Ok(())) => {}
        Some(Err(e)) => {
            log_e!("fMP4 muxer start failed: {e}");
            st.writer_failed = Some(e);
            return false;
        }
        None => return false,
    }
    match st.coord.commit_muxer_started() {
        StartDecision::StartMuxer {
            request_video_sync_frame,
        } => {
            log_i!(
                "fMP4 muxer started (video_track={:?}, audio_track={:?})",
                st.coord.video_track_index,
                st.coord.audio_track_index
            );
            request_video_sync_frame
        }
        StartDecision::NotReady => false,
    }
}

fn submit_encoded_sample(
    shared: &Arc<SharedState>,
    is_video: bool,
    data: Vec<u8>,
    raw_pts_us: i64,
    now_mono_us: i64,
    flags: u32,
) -> bool {
    let mut st = match shared.muxer_lock.lock() {
        Ok(g) => g,
        Err(_) => return false,
    };
    if st.writer_failed.is_some() {
        return false;
    }

    let mono_us = if is_video {
        st.coord.timeline.normalize_video_input_pts(raw_pts_us, now_mono_us)
    } else {
        raw_pts_us
    };

    if st.coord.timeline.pauses.is_during_pause(mono_us) {
        return false;
    }

    // Backpressure if writer thread falls behind
    let data_len = data.len();
    while st.coord.muxer_started
        && st.coord.is_write_queue_full(data_len)
        && st.writer_failed.is_none()
        && !st.writer_stop_requested
    {
        let (guard, _) = match shared
            .muxer_cv
            .wait_timeout(st, Duration::from_millis(20))
        {
            Ok(res) => res,
            Err(_) => return false,
        };
        st = guard;
    }
    if st.writer_failed.is_some() {
        return false;
    }

    st.coord.push_sample(EncodedSample {
        is_video,
        data,
        pts_us: mono_us,
        flags,
    });

    let need_sync = if !st.coord.muxer_started {
        try_start_muxer_locked(shared, &mut st, false)
    } else {
        false
    };

    if st.coord.muxer_started && st.coord.write_queue_len() > 0 {
        shared.muxer_cv.notify_all();
    }
    need_sync
}

fn run_muxer_writer_loop(shared: Arc<SharedState>) {
    let mut consecutive_errors = 0u32;

    loop {
        let (sample, track_idx) = {
            let mut st = match shared.muxer_lock.lock() {
                Ok(g) => g,
                Err(_) => return,
            };
            while st.writer_failed.is_none()
                && (!st.coord.muxer_started || st.coord.write_queue_len() == 0)
            {
                if st.writer_stop_requested
                    && (!st.coord.muxer_started || st.coord.write_queue_len() == 0)
                {
                    return;
                }
                let (guard, _) = match shared
                    .muxer_cv
                    .wait_timeout(st, Duration::from_millis(50))
                {
                    Ok(res) => res,
                    Err(_) => return,
                };
                st = guard;
            }
            if st.writer_failed.is_some() {
                return;
            }
            let Some(sample) = st.coord.pop_write_sample() else {
                continue;
            };
            let track = if sample.is_video {
                st.coord.video_track_index
            } else {
                st.coord.audio_track_index
            };
            shared.muxer_cv.notify_all();
            match track {
                Some(t) => (sample, t),
                None => continue,
            }
        };

        // Dedicated I/O lock: disk writes never block encoder drain threads from queuing samples!
        let write_res = {
            let mut io = match shared.muxer_io.lock() {
                Ok(g) => g,
                Err(_) => return,
            };
            if let Some(ref mut muxer) = *io {
                let res = muxer.write_sample(track_idx, &sample.data, sample.pts_us, sample.flags);
                if res.is_ok() {
                    shared
                        .bytes_written
                        .fetch_add(sample.data.len() as u64, Ordering::Relaxed);
                }
                res
            } else {
                return;
            }
        };

        match write_res {
            Ok(()) => {
                consecutive_errors = 0;
                if sample.is_video {
                    shared.video_frames.record_frame();
                } else {
                    shared.audio_frames.fetch_add(1, Ordering::Relaxed);
                }
            }
            Err(e) => {
                consecutive_errors += 1;
                log_e!("Muxer write error (#{consecutive_errors}): {e}");
                if consecutive_errors >= 3 {
                    if let Ok(mut st) = shared.muxer_lock.lock() {
                        st.writer_failed = Some(e);
                        st.coord.clear_write_queue();
                        shared.muxer_cv.notify_all();
                    }
                    return;
                }
            }
        }
    }
}
