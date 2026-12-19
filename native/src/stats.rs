//! Zero-allocation realtime CPU, GPU, and encoded FPS telemetry sampler.
//!
//! Replaces Java `StatsOverlayController`'s `BufferedReader` allocations with stack-buffered
//! `/proc/stat` and `/sys/class/kgsl/...` parsing plus atomic frame counting.

use std::fs::File;
use std::io::Read;
use std::sync::atomic::{AtomicU64, Ordering};

const GPU_PCT_PATHS: &[&str] = &[
    "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
    "/sys/module/ged/parameters/gpu_loading",
    "/sys/class/misc/mali0/device/utilization",
    "/sys/kernel/gpu/gpu_busy",
    "/proc/mali/utilization",
];
const GPU_PAIR_PATH: &str = "/sys/class/kgsl/kgsl-3d0/gpubusy";

#[derive(Debug, Default)]
pub struct CpuSampler {
    prev_total: Option<u64>,
    prev_idle: Option<u64>,
}

impl CpuSampler {
    pub fn new() -> Self {
        Self::default()
    }

    /// Reads `/proc/stat` into a 512-byte stack buffer and computes CPU usage percent (`0..=100`).
    pub fn sample_percent(&mut self) -> Option<u32> {
        let mut buf = [0u8; 512];
        let mut file = File::open("/proc/stat").ok()?;
        let n = file.read(&mut buf).ok()?;
        let line = std::str::from_utf8(&buf[..n]).ok()?.lines().next()?;
        let (total, idle) = parse_proc_stat_cpu_line(line)?;
        let pct = match (self.prev_total, self.prev_idle) {
            (Some(pt), Some(pi)) => {
                let dt = total.saturating_sub(pt);
                let di = idle.saturating_sub(pi);
                if dt > 0 {
                    Some((((dt.saturating_sub(di)) * 100) / dt).min(100) as u32)
                } else {
                    Some(0)
                }
            }
            _ => None,
        };
        self.prev_total = Some(total);
        self.prev_idle = Some(idle);
        pct
    }
}

pub fn parse_proc_stat_cpu_line(line: &str) -> Option<(u64, u64)> {
    let mut parts = line.split_whitespace();
    if parts.next()? != "cpu" {
        return None;
    }
    let mut values = [0u64; 10];
    let mut count = 0usize;
    for tok in parts.take(10) {
        values[count] = tok.parse::<u64>().ok()?;
        count += 1;
    }
    if count < 4 {
        return None;
    }
    let idle = values[3].saturating_add(if count > 4 { values[4] } else { 0 });
    let total: u64 = values[..count].iter().copied().sum();
    Some((total, idle))
}

/// Reads Adreno/Mali GPU utilization percentage (`0..=100`) without heap allocations.
pub fn sample_gpu_percent() -> Option<u32> {
    let mut buf = [0u8; 128];
    for &path in GPU_PCT_PATHS {
        if let Ok(mut f) = File::open(path) {
            if let Ok(n) = f.read(&mut buf) {
                if let Ok(s) = std::str::from_utf8(&buf[..n]) {
                    if let Some(pct) = parse_single_percent(s) {
                        return Some(pct);
                    }
                }
            }
        }
    }
    if let Ok(mut f) = File::open(GPU_PAIR_PATH) {
        if let Ok(n) = f.read(&mut buf) {
            if let Ok(s) = std::str::from_utf8(&buf[..n]) {
                return parse_busy_pair(s);
            }
        }
    }
    None
}

pub fn parse_single_percent(raw: &str) -> Option<u32> {
    let trimmed = raw.trim().trim_end_matches('%').trim();
    let v = trimmed.parse::<u32>().ok()?;
    Some(v.min(100))
}

pub fn parse_busy_pair(raw: &str) -> Option<u32> {
    let mut it = raw.split_whitespace();
    let busy = it.next()?.parse::<u64>().ok()?;
    let total = it.next()?.parse::<u64>().ok()?;
    if total == 0 {
        return Some(0);
    }
    Some(((busy.saturating_mul(100)) / total).min(100) as u32)
}

/// Reads `/sys/devices/system/cpu/cpuN/cpufreq/...` as a zero-alloc fallback when `/proc/stat`
/// is restricted by Android SELinux policies.
pub fn sample_cpu_freq_fallback_percent() -> Option<u32> {
    let mut cur_sum: u64 = 0;
    let mut max_sum: u64 = 0;
    let mut cur_buf = [0u8; 32];
    let mut max_buf = [0u8; 32];
    for core in 0..16u32 {
        let cur_path = format!("/sys/devices/system/cpu/cpu{core}/cpufreq/scaling_cur_freq");
        let max_path = format!("/sys/devices/system/cpu/cpu{core}/cpufreq/cpuinfo_max_freq");
        let Ok(mut cf) = File::open(&cur_path) else {
            if core == 0 {
                return None;
            }
            break;
        };
        let Ok(mut mf) = File::open(&max_path) else {
            continue;
        };
        let (Ok(cn), Ok(mn)) = (cf.read(&mut cur_buf), mf.read(&mut max_buf)) else {
            continue;
        };
        let cur = std::str::from_utf8(&cur_buf[..cn])
            .ok()
            .and_then(|s| s.trim().parse::<u64>().ok());
        let max = std::str::from_utf8(&max_buf[..mn])
            .ok()
            .and_then(|s| s.trim().parse::<u64>().ok());
        if let (Some(c), Some(m)) = (cur, max) {
            if c > 0 && m > 0 {
                cur_sum = cur_sum.saturating_add(c.min(m));
                max_sum = max_sum.saturating_add(m);
            }
        }
    }
    if max_sum == 0 {
        return None;
    }
    Some((((cur_sum.saturating_mul(100)) + (max_sum / 2)) / max_sum).min(100) as u32)
}

/// Stateful FPS + CPU + GPU + live bitrate/size tracker for the realtime Stats HUD.
#[derive(Debug, Default)]
pub struct StatsTracker {
    cpu: CpuSampler,
    prev_frames: Option<u64>,
    prev_frames_ms: u64,
    prev_bytes: Option<u64>,
    prev_bytes_ms: u64,
}

impl StatsTracker {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn reset(&mut self) {
        self.cpu = CpuSampler::new();
        self.prev_frames = None;
        self.prev_frames_ms = 0;
        self.prev_bytes = None;
        self.prev_bytes_ms = 0;
    }

    /// Samples `[fps, cpu_pct, gpu_pct]` where `-1` indicates unavailable.
    pub fn sample(&mut self, written_frames: Option<u64>, now_ms: u64) -> [i32; 3] {
        let ext = self.sample_extended(written_frames, None, now_ms);
        [ext[0], ext[1], ext[2]]
    }

    /// Samples `[fps, cpu_pct, gpu_pct, live_kbps, size_kb]` where `-1` indicates unavailable.
    pub fn sample_extended(
        &mut self,
        written_frames: Option<u64>,
        total_bytes: Option<u64>,
        now_ms: u64,
    ) -> [i32; 5] {
        let fps = match written_frames {
            Some(frames) => {
                let computed = match self.prev_frames {
                    Some(prev) if frames >= prev && now_ms > self.prev_frames_ms => {
                        let df = frames - prev;
                        let dt = now_ms - self.prev_frames_ms;
                        (((df.saturating_mul(1000)) + (dt / 2)) / dt).min(999) as i32
                    }
                    _ => -1,
                };
                self.prev_frames = Some(frames);
                self.prev_frames_ms = now_ms;
                computed
            }
            None => {
                self.prev_frames = None;
                self.prev_frames_ms = 0;
                -1
            }
        };

        let (kbps, size_kb) = match total_bytes {
            Some(bytes) => {
                let rate = match self.prev_bytes {
                    Some(prev) if bytes >= prev && now_ms > self.prev_bytes_ms => {
                        let db = bytes - prev;
                        let dt = now_ms - self.prev_bytes_ms;
                        ((db.saturating_mul(8)) / dt).min(i32::MAX as u64) as i32
                    }
                    _ => -1,
                };
                self.prev_bytes = Some(bytes);
                self.prev_bytes_ms = now_ms;
                (rate, (bytes / 1024).min(i32::MAX as u64) as i32)
            }
            None => {
                self.prev_bytes = None;
                self.prev_bytes_ms = 0;
                (-1, -1)
            }
        };

        let cpu = self
            .cpu
            .sample_percent()
            .or_else(sample_cpu_freq_fallback_percent)
            .map(|v| v as i32)
            .unwrap_or(-1);

        let gpu = sample_gpu_percent().map(|v| v as i32).unwrap_or(-1);
        [fps, cpu, gpu, kbps, size_kb]
    }
}

/// Lock-free atomic encoded frame counter shared with the Stats HUD.
#[derive(Debug, Default)]
pub struct FrameCounter {
    written_video_frames: AtomicU64,
}

impl FrameCounter {
    pub const fn new() -> Self {
        Self {
            written_video_frames: AtomicU64::new(0),
        }
    }

    #[inline]
    pub fn record_frame(&self) -> u64 {
        self.written_video_frames.fetch_add(1, Ordering::Relaxed) + 1
    }

    #[inline]
    pub fn total_frames(&self) -> u64 {
        self.written_video_frames.load(Ordering::Relaxed)
    }

    #[inline]
    pub fn reset(&self) {
        self.written_video_frames.store(0, Ordering::Relaxed);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_proc_stat_line() {
        let (t1, i1) =
            parse_proc_stat_cpu_line("cpu  100 0 50 300 50 0 0 0 0 0").unwrap();
        assert_eq!(t1, 500);
        assert_eq!(i1, 350);
    }

    #[test]
    fn parses_gpu_formats() {
        assert_eq!(parse_single_percent(" 42 %\n"), Some(42));
        assert_eq!(parse_busy_pair("  25000  100000\n"), Some(25));
        assert_eq!(parse_busy_pair("0 0"), Some(0));
    }

    #[test]
    fn stats_tracker_computes_fps_deltas_and_resets() {
        let mut tracker = StatsTracker::new();
        let s0 = tracker.sample(Some(10), 1_000);
        assert_eq!(s0[0], -1);
        let s1 = tracker.sample(Some(70), 2_000);
        assert_eq!(s1[0], 60);
        let s_idle = tracker.sample(None, 3_000);
        assert_eq!(s_idle[0], -1);
        let s_restart = tracker.sample(Some(5), 4_000);
        assert_eq!(s_restart[0], -1);

        // Live bitrate & file size delta (1_500_000 bytes in 1000ms = 12_000 kbps)
        let e0 = tracker.sample_extended(Some(10), Some(1_000_000), 5_000);
        assert_eq!(e0[4], 976);
        let e1 = tracker.sample_extended(Some(70), Some(2_500_000), 6_000);
        assert_eq!(e1[0], 60);
        assert_eq!(e1[3], 12_000);
        assert_eq!(e1[4], 2441);
    }
}
