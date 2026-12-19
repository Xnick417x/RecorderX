//! On-device Android NDK hardware smoke test for `recorderx_engine`.
//!
//! Runs directly on an Android device (Termux) and exercises:
//! 1. Full-screen HEVC hardware encoding + lock-free System Audio PCM -> AAC-LC + Pause/Resume + AMediaMuxer MP4.
//! 2. Zero-EGL `AImageReader` custom-area crop (`1080x1920` -> `480x640`) + live `update_crop_rect` + AVC hardware encode.

#[cfg(not(target_os = "android"))]
fn main() {
    eprintln!("smoke_encode requires target_os = \"android\"");
}

#[cfg(target_os = "android")]
fn main() -> Result<(), String> {
    use std::fs::OpenOptions;
    use std::os::unix::io::AsRawFd;
    use std::thread;
    use std::time::Duration;

    use recorderx_engine::config::{
        AudioQuality, AudioSource, BitrateMode, CaptureMode, EngineConfig, VideoCodec,
    };
    use recorderx_engine::crop::PixelRect;
    use recorderx_engine::ndk::media::WINDOW_FORMAT_RGBA_8888;
    use recorderx_engine::ndk::session::NativeRecordingSession;
    use recorderx_engine::ndk::sys::ensure_binder_thread_pool;
    use recorderx_engine::stats::{sample_gpu_percent, CpuSampler};

    ensure_binder_thread_pool();

    let tmp_dir = std::env::var("TMPDIR").unwrap_or_else(|_| "/data/local/tmp".into());

    // ------------------------------------------------------------------------
    // Test 1: Hardware HEVC + AAC-LC System Audio + Pause/Resume
    // ------------------------------------------------------------------------
    let full_path = format!("{tmp_dir}/rust_smoke_full_hevc.mp4");
    let full_file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .read(true)
        .write(true)
        .open(&full_path)
        .map_err(|e| format!("open {full_path}: {e}"))?;

    let cfg_full = EngineConfig {
        width: 720,
        height: 1280,
        fps: 30,
        bitrate_bps: 0, // dynamic bitrate
        bitrate_mode: BitrateMode::Vbr,
        codec: VideoCodec::Hevc,
        audio_source: AudioSource::System,
        audio_quality: AudioQuality::High,
        audio_mix_balance: recorderx_engine::audio_mixer::AudioMixBalance::Game,
        hdr_enabled: false,
        capture_mode: CaptureMode::Full,
        source_width: 720,
        source_height: 1280,
    };

    println!("[1/2] Starting FULL HEVC + AAC-LC session -> {full_path}");
    let mut session = NativeRecordingSession::start(cfg_full, full_file.as_raw_fd(), None)?;
    println!("      Active video: {:?}", session.active_video());

    // Configure surface geometry for CPU test-pattern rendering into encoder surface
    session
        .capture_window()
        .set_buffers_geometry(720, 1280, WINDOW_FORMAT_RGBA_8888)?;

    let mut phase = 0.0_f32;
    let mut pcm_bytes = vec![0u8; 1024 * 4]; // 1024 stereo frames (~23.2ms @ 44.1kHz)

    for frame_idx in 0u32..45 {
        if frame_idx == 15 {
            println!("      Pausing session for 250ms...");
            session.pause();
            thread::sleep(Duration::from_millis(250));
            println!("      Resuming session...");
            session.resume();
            println!("      Resumed! video_frames={} audio_frames={}", session.written_video_frames(), session.written_audio_frames());
        }

        // Generate 440Hz sine wave PCM16 stereo and push through lock-free ring
        for i in 0..1024 {
            let sample = (phase.sin() * 10_000.0) as i16;
            phase += 2.0 * std::f32::consts::PI * 440.0 / 44_100.0;
            let b = sample.to_le_bytes();
            pcm_bytes[i * 4] = b[0];
            pcm_bytes[i * 4 + 1] = b[1];
            pcm_bytes[i * 4 + 2] = b[0];
            pcm_bytes[i * 4 + 3] = b[1];
        }
        session.push_system_audio_pcm_le(&pcm_bytes);

        // Draw animated moving bar into encoder ANativeWindow
        session
            .capture_window()
            .lock_and_write(|dst, w, h, stride| {
                let r = ((frame_idx * 7) % 255) as u8;
                let g = ((frame_idx * 13) % 255) as u8;
                let b = 220u8;
                let bar_y = ((frame_idx as u32 * 24) % h.max(1)) as usize;
                for y in 0..h as usize {
                    let row = &mut dst[y * stride..y * stride + (w as usize) * 4];
                    let is_bar = y >= bar_y && y < bar_y + 40;
                    for px in row.chunks_exact_mut(4) {
                        px[0] = if is_bar { 255 } else { r };
                        px[1] = if is_bar { 255 } else { g };
                        px[2] = if is_bar { 255 } else { b };
                        px[3] = 255;
                    }
                }
                Ok(())
            })?;

        thread::sleep(Duration::from_millis(33));
        if frame_idx % 10 == 0 || frame_idx == 44 {
            println!("      frame {frame_idx} pushed (written v={} a={})", session.written_video_frames(), session.written_audio_frames());
        }
    }

    println!("      Calling session.stop()...");
    let summary1 = session.stop();
    let size1 = std::fs::metadata(&full_path).map(|m| m.len()).unwrap_or(0);
    println!(
        "[1/2] DONE: frames={} audio={} muxer_started={} err={:?} bytes={}",
        summary1.written_video_frames,
        summary1.written_audio_frames,
        summary1.muxer_started,
        summary1.fatal_error,
        size1
    );
    assert!(summary1.muxer_started, "Test 1 muxer did not start");
    assert!(summary1.fatal_error.is_none(), "Test 1 fatal error: {:?}", summary1.fatal_error);
    assert!(summary1.written_video_frames >= 10, "Test 1 too few video frames");
    assert!(summary1.written_audio_frames >= 5, "Test 1 too few audio frames");
    assert!(size1 > 10_000, "Test 1 MP4 too small: {size1}");

    // ------------------------------------------------------------------------
    // Test 2: Zero-EGL Custom Area Native Crop (1080x1920 -> 480x640) + Live MOVE
    // ------------------------------------------------------------------------
    let crop_path = format!("{tmp_dir}/rust_smoke_area_avc.mp4");
    let crop_file = OpenOptions::new()
        .create(true)
        .truncate(true)
        .read(true)
        .write(true)
        .open(&crop_path)
        .map_err(|e| format!("open {crop_path}: {e}"))?;

    let cfg_area = EngineConfig {
        width: 480,
        height: 640,
        fps: 30,
        bitrate_bps: 6_000_000,
        bitrate_mode: BitrateMode::Vbr,
        codec: VideoCodec::Avc,
        audio_source: AudioSource::None,
        audio_quality: AudioQuality::High,
        audio_mix_balance: recorderx_engine::audio_mixer::AudioMixBalance::Game,
        hdr_enabled: false,
        capture_mode: CaptureMode::CustomArea,
        source_width: 1080,
        source_height: 1920,
    };
    let initial_crop = PixelRect {
        left: 100,
        top: 200,
        right: 580,
        bottom: 840,
    };

    println!("[2/2] Starting AREA Zero-EGL Crop session (1080x1920 -> 480x640) -> {crop_path}");
    let mut crop_session =
        NativeRecordingSession::start(cfg_area, crop_file.as_raw_fd(), Some(initial_crop))?;
    println!("      Active video: {:?}", crop_session.active_video());

    crop_session
        .capture_window()
        .set_buffers_geometry(1080, 1920, WINDOW_FORMAT_RGBA_8888)?;

    for frame_idx in 0u32..30 {
        if frame_idx == 15 {
            println!("      Live MOVE AREA to (300, 500)-(780, 1140)...");
            crop_session.update_crop_rect(PixelRect {
                left: 300,
                top: 500,
                right: 780,
                bottom: 1140,
            });
        }
        crop_session
            .capture_window()
            .lock_and_write(|dst, w, h, stride| {
                let c = ((frame_idx * 9) % 255) as u8;
                for y in 0..h as usize {
                    let row = &mut dst[y * stride..y * stride + (w as usize) * 4];
                    for px in row.chunks_exact_mut(4) {
                        px[0] = c;
                        px[1] = 255u8.wrapping_sub(c);
                        px[2] = 64;
                        px[3] = 255;
                    }
                }
                Ok(())
            })?;
        thread::sleep(Duration::from_millis(33));
    }

    let summary2 = crop_session.stop();
    let size2 = std::fs::metadata(&crop_path).map(|m| m.len()).unwrap_or(0);
    println!(
        "[2/2] DONE: frames={} muxer_started={} err={:?} bytes={}",
        summary2.written_video_frames,
        summary2.muxer_started,
        summary2.fatal_error,
        size2
    );
    assert!(summary2.muxer_started, "Test 2 muxer did not start");
    assert!(summary2.fatal_error.is_none(), "Test 2 fatal error: {:?}", summary2.fatal_error);
    assert!(summary2.written_video_frames >= 10, "Test 2 too few video frames");
    assert!(size2 > 5_000, "Test 2 MP4 too small: {size2}");

    // Quick stats sampler check
    let mut cpu = CpuSampler::new();
    let _ = cpu.sample_percent();
    thread::sleep(Duration::from_millis(100));
    println!(
        "[STATS] CPU={:?}% GPU={:?}%",
        cpu.sample_percent(),
        sample_gpu_percent()
    );

    println!("ALL ON-DEVICE NDK HARDWARE TESTS PASSED!");
    Ok(())
}
