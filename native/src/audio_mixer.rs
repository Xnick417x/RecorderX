//! Lock-free SPSC PCM ring buffer and zero-allocation 16-bit stereo PCM mixer.
//!
//! Used by the native recording engine to mix System Audio (fed from Java's
//! `AudioPlaybackCaptureConfiguration`) with native `AAudio` Microphone capture
//! without heap allocations or GC pauses on the audio thread.

use std::cell::UnsafeCell;
use std::sync::atomic::{AtomicUsize, Ordering};

pub const PCM_CHANNELS: usize = 2;
pub const PCM_BYTES_PER_SAMPLE: usize = 2;
pub const PCM_BYTES_PER_FRAME: usize = PCM_CHANNELS * PCM_BYTES_PER_SAMPLE; // 4 bytes (16-bit stereo)

/// Power-of-two lock-free Single-Producer Single-Consumer ring buffer for `i16` PCM samples.
///
/// Safety invariant: at most one thread calls `push_samples` (producer) and at most one
/// thread calls `pop_samples` (consumer) concurrently.
pub struct SpscPcmRing {
    buf: Box<[UnsafeCell<i16>]>,
    mask: usize,
    head: AtomicUsize, // written by consumer, read by producer
    tail: AtomicUsize, // written by producer, read by consumer
}

// SAFETY: Single-producer / single-consumer protocol enforced via Acquire/Release atomics
// on disjoint slices of `buf`.
unsafe impl Sync for SpscPcmRing {}
unsafe impl Send for SpscPcmRing {}

impl SpscPcmRing {
    /// Creates a ring buffer whose capacity is rounded up to the next power of two (min 1024 samples).
    pub fn with_capacity_samples(min_samples: usize) -> Self {
        let cap = min_samples.max(1024).next_power_of_two();
        let mut vec = Vec::with_capacity(cap);
        for _ in 0..cap {
            vec.push(UnsafeCell::new(0i16));
        }
        Self {
            buf: vec.into_boxed_slice(),
            mask: cap - 1,
            head: AtomicUsize::new(0),
            tail: AtomicUsize::new(0),
        }
    }

    #[inline]
    pub fn capacity(&self) -> usize {
        self.mask + 1
    }

    #[inline]
    pub fn available_read(&self) -> usize {
        let tail = self.tail.load(Ordering::Acquire);
        let head = self.head.load(Ordering::Relaxed);
        tail.wrapping_sub(head)
    }

    #[inline]
    pub fn available_write(&self) -> usize {
        let head = self.head.load(Ordering::Acquire);
        let tail = self.tail.load(Ordering::Relaxed);
        self.capacity().saturating_sub(tail.wrapping_sub(head))
    }

    /// Pushes as many samples as fit without blocking. Returns the count written.
    ///
    /// # Safety
    /// Caller must ensure only a single producer thread calls `push_samples` at a time.
    pub unsafe fn push_samples(&self, src: &[i16]) -> usize {
        let tail = self.tail.load(Ordering::Relaxed);
        let head = self.head.load(Ordering::Acquire);
        let free = self.capacity().saturating_sub(tail.wrapping_sub(head));
        let count = src.len().min(free);
        if count == 0 {
            return 0;
        }
        for (i, &sample) in src.iter().take(count).enumerate() {
            let idx = (tail.wrapping_add(i)) & self.mask;
            *self.buf[idx].get() = sample;
        }
        self.tail.store(tail.wrapping_add(count), Ordering::Release);
        count
    }

    /// Pops up to `dst.len()` samples into `dst`. Returns the count read.
    ///
    /// # Safety
    /// Caller must ensure only a single consumer thread calls `pop_samples` at a time.
    pub unsafe fn pop_samples(&self, dst: &mut [i16]) -> usize {
        let head = self.head.load(Ordering::Relaxed);
        let tail = self.tail.load(Ordering::Acquire);
        let avail = tail.wrapping_sub(head);
        let count = dst.len().min(avail);
        if count == 0 {
            return 0;
        }
        for (i, out) in dst.iter_mut().take(count).enumerate() {
            let idx = (head.wrapping_add(i)) & self.mask;
            *out = *self.buf[idx].get();
        }
        self.head.store(head.wrapping_add(count), Ordering::Release);
        count
    }

    /// Discards all unread samples (consumer side).
    ///
    /// # Safety
    /// Must only be called from the consumer thread or when no producer is running.
    pub unsafe fn clear_consumer(&self) {
        let tail = self.tail.load(Ordering::Acquire);
        self.head.store(tail, Ordering::Release);
    }
}

/// Configurable SYS/MIC mix preset with integrated mic noise-gate floor.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum AudioMixBalance {
    /// 100% System / 100% Mic with light noise gate
    Game = 0,
    /// 80% System / 145% Mic with moderate noise gate
    Balanced = 1,
    /// 55% System / 195% Mic with firm noise gate (voice cuts over loud games)
    VoiceBoost = 2,
}

impl AudioMixBalance {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            1 => Self::Balanced,
            2 => Self::VoiceBoost,
            _ => Self::Game,
        }
    }

    #[inline]
    pub fn gains(self) -> (f32, f32, i32) {
        match self {
            Self::Game => (1.0, 1.0, 220),
            Self::Balanced => (0.80, 1.45, 300),
            Self::VoiceBoost => (0.55, 1.95, 360),
        }
    }
}

/// Applies noise-gate suppression and gain boost to a mic PCM chunk in-place.
pub fn apply_mic_gain_and_gate_in_place(mic: &mut [i16], balance: AudioMixBalance) {
    let (_, mic_gain, gate_peak) = balance.gains();
    let peak = mic.iter().map(|&s| (s as i32).abs()).max().unwrap_or(0);
    if peak < gate_peak {
        // Gentle 8x attenuation instead of hard zeroing prevents abrupt digital pumping
        for s in mic.iter_mut() {
            *s = (*s) / 8;
        }
        return;
    }
    if (mic_gain - 1.0).abs() > 0.01 {
        for s in mic.iter_mut() {
            let scaled = ((*s as f32) * mic_gain).round() as i32;
            *s = soft_limit_i16(scaled);
        }
    }
}

/// Mixes `mic` PCM samples into `primary` in-place using the active mix balance,
/// noise-gate floor, and soft-limiting headroom.
pub fn mix_i16_balanced_in_place(
    primary: &mut [i16],
    mic: &[i16],
    mic_muted: bool,
    balance: AudioMixBalance,
) {
    if mic_muted {
        return;
    }
    let (sys_gain, mic_gain, gate_peak) = balance.gains();
    let len = primary.len().min(mic.len());
    let mic_peak = mic[..len].iter().map(|&s| (s as i32).abs()).max().unwrap_or(0);
    let mic_active = mic_peak >= gate_peak;
    for i in 0..len {
        let p = ((primary[i] as f32) * sys_gain).round() as i32;
        let m = if mic_active {
            ((mic[i] as f32) * mic_gain).round() as i32
        } else {
            (mic[i] as i32) / 8
        };
        primary[i] = soft_limit_i16(p + m);
    }
}

/// Mixes `mic` PCM samples into `primary` in-place with smooth soft-limiting when both
/// streams peak simultaneously (prevents harsh digital wrap-around distortion).
pub fn mix_i16_in_place(primary: &mut [i16], mic: &[i16], mic_muted: bool) {
    if mic_muted {
        return;
    }
    let len = primary.len().min(mic.len());
    for i in 0..len {
        let sum = (primary[i] as i32) + (mic[i] as i32);
        primary[i] = soft_limit_i16(sum);
    }
}

/// Converts raw little-endian PCM16 bytes into `i16` samples and mixes or copies into `out_le_bytes`.
pub fn write_i16_le_bytes(samples: &[i16], out_bytes: &mut [u8]) -> usize {
    let n = samples.len().min(out_bytes.len() / 2);
    for (i, &s) in samples.iter().take(n).enumerate() {
        let b = s.to_le_bytes();
        out_bytes[i * 2] = b[0];
        out_bytes[i * 2 + 1] = b[1];
    }
    n * 2
}

/// Reads little-endian PCM16 bytes into `i16` samples.
pub fn read_i16_le_bytes(src_bytes: &[u8], out_samples: &mut [i16]) -> usize {
    let n = (src_bytes.len() / 2).min(out_samples.len());
    for i in 0..n {
        out_samples[i] = i16::from_le_bytes([src_bytes[i * 2], src_bytes[i * 2 + 1]]);
    }
    n
}

/// Soft-limiting clamp for summed 16-bit audio (`-65536..=65534` -> `-32768..=32767`).
/// Linear below ~85% headroom, smooth knee compression above to eliminate harsh clipping.
#[inline]
pub fn soft_limit_i16(sample: i32) -> i16 {
    const KNEE: i32 = 28_000;
    const MAX: i32 = 32_767;
    if sample.abs() <= KNEE {
        sample as i16
    } else {
        let sign = if sample < 0 { -1 } else { 1 };
        let excess = (sample.abs() - KNEE) as f32;
        let headroom = (MAX - KNEE) as f32;
        // Smooth asymptotic knee: approaches MAX without exceeding it.
        let compressed = (KNEE as f32) + headroom * (excess / (excess + headroom));
        (sign * (compressed as i32)).clamp(i16::MIN as i32, i16::MAX as i32) as i16
    }
}

/// Converts a stereo 16-bit PCM byte count into duration in microseconds.
#[inline]
pub fn pcm_bytes_to_duration_us(bytes: usize, sample_rate: u32) -> i64 {
    let frames = (bytes / PCM_BYTES_PER_FRAME) as i64;
    let rate = sample_rate.max(1) as i64;
    frames.saturating_mul(1_000_000) / rate
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spsc_ring_wraps_cleanly() {
        let ring = SpscPcmRing::with_capacity_samples(1024);
        assert_eq!(ring.capacity(), 1024);

        let chunk: Vec<i16> = (0..700).map(|i| i as i16).collect();
        let mut out = vec![0i16; 700];

        // Push & pop 5 times so indices wrap past capacity multiple times
        for _ in 0..5 {
            let written = unsafe { ring.push_samples(&chunk) };
            assert_eq!(written, 700);
            let read = unsafe { ring.pop_samples(&mut out) };
            assert_eq!(read, 700);
            assert_eq!(out, chunk);
        }
        assert_eq!(ring.available_read(), 0);
    }

    #[test]
    fn mixer_respects_mute_and_soft_limits() {
        let mut primary = [20_000i16, -20_000, 1000, -1000];
        let mic = [25_000i16, -25_000, 500, -500];

        // Muted -> untouched
        let mut muted_copy = primary;
        mix_i16_in_place(&mut muted_copy, &mic, true);
        assert_eq!(muted_copy, primary);

        // Unmuted -> linear in safe range, soft-limited at extremes
        mix_i16_in_place(&mut primary, &mic, false);
        assert!(primary[0] > 28_000 && primary[0] < i16::MAX);
        assert!(primary[1] < -28_000 && primary[1] > i16::MIN);
        assert_eq!(primary[2], 1500);
        assert_eq!(primary[3], -1500);
    }

    #[test]
    fn pcm_duration_math() {
        // 48000 stereo frames = 192000 bytes = 1_000_000 us
        assert_eq!(pcm_bytes_to_duration_us(192_000, 48_000), 1_000_000);
    }

    #[test]
    fn mix_balance_ducks_game_boosts_voice_and_gates_noise() {
        // Low-level mic hiss (< 360) should be gated down cleanly in VoiceBoost
        let mut quiet_mic = [80i16, -64, 120, -96];
        apply_mic_gain_and_gate_in_place(&mut quiet_mic, AudioMixBalance::VoiceBoost);
        assert!(quiet_mic.iter().all(|&s| s.abs() <= 15));

        // Loud voice over game audio ducks system to 55% and boosts mic to 195%
        let mut sys = [10_000i16, -10_000, 10_000, -10_000];
        let voice = [4_000i16, -4_000, 4_000, -4_000];
        mix_i16_balanced_in_place(&mut sys, &voice, false, AudioMixBalance::VoiceBoost);
        // Expected: 5500 + 7800 = 13300
        assert_eq!(sys[0], 13_300);
        assert_eq!(sys[1], -13_300);
    }
}
