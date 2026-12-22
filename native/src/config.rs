//! Video, audio, crop, and encoder configuration logic ported from
//! `SettingsManager.java` and `RecordingSession.java`.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum VideoCodec {
    Avc = 0,
    Hevc = 1,
    Av1 = 2,
    Av1Software = 3,
}

impl VideoCodec {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            1 => Self::Hevc,
            2 => Self::Av1,
            3 => Self::Av1Software,
            _ => Self::Avc,
        }
    }

    pub fn mime_type(self) -> &'static str {
        match self {
            Self::Avc => "video/avc",
            Self::Hevc => "video/hevc",
            Self::Av1 | Self::Av1Software => "video/av01",
        }
    }

    pub fn is_software_av1(self) -> bool {
        matches!(self, Self::Av1Software)
    }

    pub fn i_frame_interval_secs(self) -> i32 {
        match self {
            Self::Hevc => 3,
            Self::Avc | Self::Av1 | Self::Av1Software => 2,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum BitrateMode {
    /// MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR = 1
    Vbr = 1,
    /// MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR = 2
    Cbr = 2,
}

impl BitrateMode {
    pub fn from_setting_index(idx: i32) -> Self {
        if idx == 1 {
            Self::Cbr
        } else {
            Self::Vbr
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum AudioSource {
    None = 0,
    Mic = 1,
    System = 2,
    SystemAndMic = 3,
}

impl AudioSource {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            0 => Self::None,
            1 => Self::Mic,
            3 => Self::SystemAndMic,
            _ => Self::System,
        }
    }

    pub fn uses_system_audio(self) -> bool {
        matches!(self, Self::System | Self::SystemAndMic)
    }

    pub fn uses_mic(self) -> bool {
        matches!(self, Self::Mic | Self::SystemAndMic)
    }

    pub fn is_enabled(self) -> bool {
        !matches!(self, Self::None)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum AudioQuality {
    Low = 0,
    High = 1,
    Extreme = 2,
}

impl AudioQuality {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            0 => Self::Low,
            2 => Self::Extreme,
            _ => Self::High,
        }
    }

    pub fn target_sample_rate(self) -> u32 {
        match self {
            Self::Low => 32_000,
            Self::High => 44_100,
            Self::Extreme => 48_000,
        }
    }

    pub fn target_bitrate_bps(self) -> u32 {
        match self {
            Self::Low => 64_000,
            Self::High => 128_000,
            Self::Extreme => 320_000,
        }
    }

    pub fn candidate_sample_rates(self) -> &'static [u32] {
        match self {
            Self::Low => &[32_000, 44_100, 48_000],
            Self::High => &[44_100, 48_000],
            Self::Extreme => &[48_000, 44_100],
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum CaptureMode {
    Full = 0,
    SingleApp = 1,
    CustomArea = 2,
}

impl CaptureMode {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            1 => Self::SingleApp,
            2 => Self::CustomArea,
            _ => Self::Full,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct NormalizedRect {
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

impl NormalizedRect {
    pub const DEFAULT: Self = Self {
        left: 0.15,
        top: 0.20,
        right: 0.85,
        bottom: 0.70,
    };

    pub fn sanitized(self) -> Self {
        let left = self.left.clamp(0.0, 0.9);
        let top = self.top.clamp(0.0, 0.9);
        let right = self.right.clamp(left + 0.1, 1.0);
        let bottom = self.bottom.clamp(top + 0.1, 1.0);
        if right - left < 0.1 || bottom - top < 0.1 {
            Self::DEFAULT
        } else {
            Self {
                left,
                top,
                right,
                bottom,
            }
        }
    }

    pub fn width(self) -> f32 {
        (self.right - self.left).max(0.0)
    }

    pub fn height(self) -> f32 {
        (self.bottom - self.top).max(0.0)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EngineConfig {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    /// `0` means dynamic bitrate (`compute_dynamic_bitrate`).
    pub bitrate_bps: u32,
    pub bitrate_mode: BitrateMode,
    pub codec: VideoCodec,
    pub audio_source: AudioSource,
    pub audio_quality: AudioQuality,
    pub audio_mix_balance: crate::audio_mixer::AudioMixBalance,
    pub hdr_enabled: bool,
    pub capture_mode: CaptureMode,
    /// Source screen dimensions for CustomArea mode (`0` falls back to `width`/`height`).
    pub source_width: u32,
    pub source_height: u32,
}

impl EngineConfig {
    pub fn effective_bitrate_bps(&self) -> u32 {
        if self.bitrate_bps > 0 {
            self.bitrate_bps
        } else {
            compute_dynamic_bitrate(self.width, self.height, self.fps, self.codec)
        }
    }

    pub fn repeat_previous_frame_after_us(&self) -> i64 {
        // Preserves static-screen safety: at least every 1/fps (capped at 100ms).
        let fps = self.fps.max(1) as i64;
        (1_000_000_i64 / fps).min(100_000)
    }
}

pub fn align_nearest(value: u32, alignment: u32) -> u32 {
    let a = alignment.max(2);
    let aligned = ((value + (a / 2)) / a) * a;
    if aligned == 0 { a } else { aligned }
}

pub fn align_down(value: u32, alignment: u32) -> u32 {
    let a = alignment.max(2);
    let aligned = (value / a) * a;
    if aligned == 0 { a } else { aligned }
}

/// Computes screen-shaped recording dimensions matching `SettingsManager.getResolutionDimensions`.
/// Never clamps portrait 4K down to landscape 16:9 bounds (preserves PR #9 fix).
pub fn resolve_screen_shaped_dimensions(
    screen_w: u32,
    screen_h: u32,
    resolution_index: i32,
    is_landscape: bool,
    width_alignment: u32,
    height_alignment: u32,
) -> (u32, u32) {
    let sw = if screen_w > 0 { screen_w } else { 1080 };
    let sh = if screen_h > 0 { screen_h } else { 1920 };
    let short_side = sw.min(sh);
    let long_side = sw.max(sh);

    let preset_short = match resolution_index {
        1 => 2160,
        2 => 1440,
        3 => 1080,
        4 => 720,
        5 => 480,
        _ => short_side,
    };

    let target_long = if (1..=5).contains(&resolution_index) {
        (((preset_short as f64) * (long_side as f64)) / (short_side as f64)).round() as u32
    } else {
        long_side
    };

    let (raw_w, raw_h) = if is_landscape {
        (target_long, preset_short)
    } else {
        (preset_short, target_long)
    };

    (
        align_nearest(raw_w, width_alignment),
        align_nearest(raw_h, height_alignment),
    )
}

/// Computes aligned custom crop output dimensions (`>= 176px` minimum per encoder requirements).
pub fn resolve_crop_dimensions(
    screen_w: u32,
    screen_h: u32,
    norm: NormalizedRect,
    width_alignment: u32,
    height_alignment: u32,
) -> (u32, u32) {
    let norm = norm.sanitized();
    let raw_w = ((screen_w as f32) * norm.width()).round().max(176.0) as u32;
    let raw_h = ((screen_h as f32) * norm.height()).round().max(176.0) as u32;
    (
        align_nearest(raw_w, width_alignment).max(176),
        align_nearest(raw_h, height_alignment).max(176),
    )
}

/// Exact port of `RecordingSession.computeDynamicBitrate`.
/// Returns balanced bitrate in bps in `[4_000_000, 48_000_000]`, rounded to 1 Mbps steps.
pub fn compute_dynamic_bitrate(width: u32, height: u32, fps: u32, codec: VideoCodec) -> u32 {
    let pixels = (width as u64).saturating_mul(height as u64).max(1);
    let safe_fps = fps.max(1) as f64;
    let res_scale = ((pixels as f64) / 2_073_600.0_f64).powf(0.85_f64);
    let fps_scale = (safe_fps / 30.0_f64).powf(0.65_f64);
    let codec_factor = match codec {
        VideoCodec::Av1 | VideoCodec::Av1Software => 0.70_f64,
        VideoCodec::Hevc => 0.78_f64,
        VideoCodec::Avc => 1.00_f64,
    };
    let raw_bps = (9_000_000.0_f64 * res_scale * fps_scale * codec_factor).round() as u64;
    let rounded_bps = ((raw_bps + 500_000) / 1_000_000) * 1_000_000;
    rounded_bps.clamp(4_000_000, 48_000_000) as u32
}

/// Ordered candidate encoder attempt for `AMediaCodec` setup with fallback.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EncoderAttempt {
    pub codec_name: Option<&'static str>,
    pub mime: &'static str,
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_bps: u32,
    pub bitrate_mode: BitrateMode,
    pub is_software: bool,
}

pub const SW_AV1_MAX_LONG_SIDE: u32 = 1920;

/// Builds the ordered fallback ladder preserving RecorderX's rules:
/// - Explicit `Av1Software` tries aspect-fitted `c2.android.av1.encoder` rungs (<=1080p short edge, <=60fps) first.
/// - Hardware codecs try requested resolution + FPS first (PR #9 fix), then CBR->VBR, then AVC fallback.
pub fn build_encoder_fallback_ladder(cfg: &EngineConfig) -> Vec<EncoderAttempt> {
    let mut ladder = Vec::new();
    let req_w = align_down(cfg.width.max(16), 2);
    let req_h = align_down(cfg.height.max(16), 2);
    let req_fps = cfg.fps.clamp(15, 240);
    let primary_mode = cfg.bitrate_mode;
    let alt_mode = match primary_mode {
        BitrateMode::Cbr => BitrateMode::Vbr,
        BitrateMode::Vbr => BitrateMode::Cbr,
    };

    let push_sw_av1_rungs = |out: &mut Vec<EncoderAttempt>| {
        let short_side = req_w.min(req_h);
        let long_side = req_w.max(req_h);
        let landscape = req_w >= req_h;
        let sw_fps = req_fps.min(60);
        for &cap_short in &[1080_u32, 720, 480] {
            let mut s = short_side.min(cap_short);
            let mut l = (((s as f64) * (long_side as f64)) / (short_side.max(1) as f64)).round() as u32;
            // The software encoder refuses anything over 1920 on either side
            if l > SW_AV1_MAX_LONG_SIDE {
                l = SW_AV1_MAX_LONG_SIDE;
                s = (((l as f64) * (short_side as f64)) / (long_side as f64)).round() as u32;
            }
            let (w, h) = if landscape {
                (align_down(l, 2), align_down(s, 2))
            } else {
                (align_down(s, 2), align_down(l, 2))
            };
            let br = if cfg.bitrate_bps > 0 {
                cfg.bitrate_bps.min(18_000_000)
            } else {
                compute_dynamic_bitrate(w, h, sw_fps, VideoCodec::Av1Software)
            };
            out.push(EncoderAttempt {
                codec_name: Some("c2.android.av1.encoder"),
                mime: "video/av01",
                width: w,
                height: h,
                fps: sw_fps,
                bitrate_bps: br,
                bitrate_mode: BitrateMode::Vbr,
                is_software: true,
            });
        }
    };

    if cfg.codec.is_software_av1() {
        push_sw_av1_rungs(&mut ladder);
    } else {
        let br = cfg.effective_bitrate_bps();
        // 1. Requested codec, preferred bitrate mode, exact screen-shaped size & FPS
        ladder.push(EncoderAttempt {
            codec_name: None,
            mime: cfg.codec.mime_type(),
            width: req_w,
            height: req_h,
            fps: req_fps,
            bitrate_bps: br,
            bitrate_mode: primary_mode,
            is_software: false,
        });
        // 2. Requested codec, alternate bitrate mode
        ladder.push(EncoderAttempt {
            codec_name: None,
            mime: cfg.codec.mime_type(),
            width: req_w,
            height: req_h,
            fps: req_fps,
            bitrate_bps: br,
            bitrate_mode: alt_mode,
            is_software: false,
        });
        // 3. If HW AV1 failed, exhaust SW AV1 before dropping to H.264
        if matches!(cfg.codec, VideoCodec::Av1) {
            push_sw_av1_rungs(&mut ladder);
        }
        // 4. Cap high-FPS > 60 down to 60 on requested codec
        if req_fps > 60 {
            let br60 = if cfg.bitrate_bps > 0 {
                cfg.bitrate_bps
            } else {
                compute_dynamic_bitrate(req_w, req_h, 60, cfg.codec)
            };
            ladder.push(EncoderAttempt {
                codec_name: None,
                mime: cfg.codec.mime_type(),
                width: req_w,
                height: req_h,
                fps: 60,
                bitrate_bps: br60,
                bitrate_mode: BitrateMode::Vbr,
                is_software: false,
            });
        }
    }

    // 5. Universal safe AVC fallback ladder
    let avc_br = if cfg.bitrate_bps > 0 {
        cfg.bitrate_bps
    } else {
        compute_dynamic_bitrate(req_w, req_h, req_fps.min(60), VideoCodec::Avc)
    };
    ladder.push(EncoderAttempt {
        codec_name: None,
        mime: "video/avc",
        width: req_w,
        height: req_h,
        fps: req_fps.min(60),
        bitrate_bps: avc_br,
        bitrate_mode: BitrateMode::Vbr,
        is_software: false,
    });
    // 6. Guaranteed 720p30 AVC floor
    let (f_w, f_h) = if req_w >= req_h { (1280, 720) } else { (720, 1280) };
    ladder.push(EncoderAttempt {
        codec_name: None,
        mime: "video/avc",
        width: f_w,
        height: f_h,
        fps: 30,
        bitrate_bps: 8_000_000,
        bitrate_mode: BitrateMode::Vbr,
        is_software: false,
    });

    ladder
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn portrait_4k_preserves_device_aspect_ratio() {
        // OnePlus 15 / S25 portrait tall display (e.g. 1440x3168) -> 4K short side = 2160
        let (w, h) = resolve_screen_shaped_dimensions(1440, 3168, 1, false, 2, 2);
        assert_eq!(w, 2160);
        assert_eq!(h, 4752);
    }

    #[test]
    fn dynamic_bitrate_matches_java_formula() {
        // 1080x1920 @ 30fps AVC => 9 Mbps exact
        assert_eq!(compute_dynamic_bitrate(1080, 1920, 30, VideoCodec::Avc), 9_000_000);
        // 1080x1920 @ 60fps HEVC => ~11 Mbps
        assert_eq!(compute_dynamic_bitrate(1080, 1920, 60, VideoCodec::Hevc), 11_000_000);
        // 2160x3840 @ 120fps AVC clamps at 48 Mbps
        assert_eq!(compute_dynamic_bitrate(2160, 3840, 120, VideoCodec::Avc), 48_000_000);
        // 480x854 @ 24fps AV1 clamps at 4 Mbps floor
        assert_eq!(compute_dynamic_bitrate(480, 854, 24, VideoCodec::Av1), 4_000_000);
    }

    #[test]
    fn crop_dimensions_respect_minimum_and_alignment() {
        let tiny = NormalizedRect {
            left: 0.45,
            top: 0.45,
            right: 0.55,
            bottom: 0.55,
        };
        let (w, h) = resolve_crop_dimensions(1080, 2400, tiny, 16, 16);
        assert!(w >= 176 && w % 16 == 0);
        assert!(h >= 176 && h % 16 == 0);
    }

    #[test]
    fn software_av1_ladder_tries_c2_av1_before_avc() {
        let cfg = EngineConfig {
            width: 1440,
            height: 3168,
            fps: 120,
            bitrate_bps: 0,
            bitrate_mode: BitrateMode::Vbr,
            codec: VideoCodec::Av1Software,
            audio_source: AudioSource::System,
            audio_quality: AudioQuality::High,
            audio_mix_balance: crate::audio_mixer::AudioMixBalance::Game,
            hdr_enabled: false,
            capture_mode: CaptureMode::Full,
            source_width: 1440,
            source_height: 3168,
        };
        let ladder = build_encoder_fallback_ladder(&cfg);
        assert_eq!(ladder[0].codec_name, Some("c2.android.av1.encoder"));
        assert_eq!((ladder[0].width, ladder[0].height), (872, 1920));
        assert_eq!(ladder[0].fps, 60);
        assert_eq!(ladder.last().unwrap().mime, "video/avc");
    }
}
