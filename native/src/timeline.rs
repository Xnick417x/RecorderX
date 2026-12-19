//! A/V synchronization clock mapper and pause/resume timeline ported from `RecordingSession.java`.
//!
//! Guarantees:
//! - Pause intervals are subtracted cleanly from both video and audio PTS.
//! - Samples arriving *during* a pause interval are flagged as droppable.
//! - Video encoder timestamps using an arbitrary epoch are mapped onto `CLOCK_MONOTONIC`
//!   when they deviate beyond `ENCODER_MONOTONIC_TOLERANCE_US` (5 seconds).
//! - Output PTS for both video and audio tracks are strictly monotonically increasing.

pub const ENCODER_MONOTONIC_TOLERANCE_US: i64 = 5_000_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PauseInterval {
    pub start_us: i64,
    pub end_us: i64,
}

impl PauseInterval {
    pub fn duration_us(&self) -> i64 {
        (self.end_us - self.start_us).max(0)
    }
}

#[derive(Debug, Default)]
pub struct PauseTimeline {
    intervals: Vec<PauseInterval>,
    active_pause_start_us: Option<i64>,
}

impl PauseTimeline {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn is_paused(&self) -> bool {
        self.active_pause_start_us.is_some()
    }

    pub fn begin_pause(&mut self, now_mono_us: i64) -> bool {
        if self.active_pause_start_us.is_some() {
            return false;
        }
        self.active_pause_start_us = Some(now_mono_us);
        true
    }

    pub fn end_pause(&mut self, now_mono_us: i64) -> bool {
        let Some(start) = self.active_pause_start_us.take() else {
            return false;
        };
        if now_mono_us > start {
            self.intervals.push(PauseInterval {
                start_us: start,
                end_us: now_mono_us,
            });
        }
        true
    }

    /// Returns `true` if `mono_us` falls inside an active or historical pause window.
    pub fn is_during_pause(&self, mono_us: i64) -> bool {
        if let Some(start) = self.active_pause_start_us {
            if mono_us >= start {
                return true;
            }
        }
        self.intervals
            .iter()
            .any(|p| mono_us >= p.start_us && mono_us < p.end_us)
    }

    /// Subtracts all pause time elapsed prior to `mono_us`.
    pub fn adjust_for_pauses_us(&self, mono_us: i64) -> i64 {
        let mut paused_us: i64 = 0;
        for p in &self.intervals {
            if mono_us >= p.end_us {
                paused_us = paused_us.saturating_add(p.duration_us());
            } else if mono_us > p.start_us {
                paused_us = paused_us.saturating_add(mono_us - p.start_us);
            }
        }
        if let Some(start) = self.active_pause_start_us {
            if mono_us > start {
                paused_us = paused_us.saturating_add(mono_us - start);
            }
        }
        mono_us.saturating_sub(paused_us)
    }

    pub fn total_paused_us(&self, now_mono_us: i64) -> i64 {
        let completed: i64 = self.intervals.iter().map(PauseInterval::duration_us).sum();
        let active = self
            .active_pause_start_us
            .map(|s| (now_mono_us - s).max(0))
            .unwrap_or(0);
        completed.saturating_add(active)
    }

    pub fn reset(&mut self) {
        self.intervals.clear();
        self.active_pause_start_us = None;
    }
}

#[derive(Debug, Default)]
pub struct AvTimelineMapper {
    pub pauses: PauseTimeline,
    origin_us: Option<i64>,
    video_clock_offset_us: i64,
    video_clock_offset_resolved: bool,
    last_video_pts_us: Option<i64>,
    last_audio_pts_us: Option<i64>,
}

impl AvTimelineMapper {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn reset(&mut self) {
        self.pauses.reset();
        self.origin_us = None;
        self.video_clock_offset_us = 0;
        self.video_clock_offset_resolved = false;
        self.last_video_pts_us = None;
        self.last_audio_pts_us = None;
    }

    /// Normalizes a raw `AMediaCodec` video presentation timestamp into the shared monotonic clock domain.
    pub fn normalize_video_input_pts(&mut self, encoder_pts_us: i64, now_mono_us: i64) -> i64 {
        if !self.video_clock_offset_resolved {
            let delta = now_mono_us.saturating_sub(encoder_pts_us);
            self.video_clock_offset_us = if delta.abs() > ENCODER_MONOTONIC_TOLERANCE_US {
                delta
            } else {
                0
            };
            self.video_clock_offset_resolved = true;
        }
        encoder_pts_us.saturating_add(self.video_clock_offset_us)
    }

    /// Establishes the shared origin (`origin_us`) from the earliest pending video/audio monotonic timestamp.
    pub fn ensure_origin_us(&mut self, candidate_mono_us: i64) -> i64 {
        let adjusted = self.pauses.adjust_for_pauses_us(candidate_mono_us);
        match self.origin_us {
            Some(existing) => existing,
            None => {
                self.origin_us = Some(adjusted);
                adjusted
            }
        }
    }

    /// Sets `origin_us` explicitly (used when flushing queued video & audio at muxer start).
    pub fn set_origin_from_mono(&mut self, earliest_mono_us: i64) {
        self.origin_us = Some(self.pauses.adjust_for_pauses_us(earliest_mono_us));
    }

    /// Computes final strictly-monotonic muxer PTS (in microseconds starting at 0).
    pub fn finalize_muxer_pts(&mut self, mono_us: i64, is_video: bool) -> i64 {
        let origin = self.ensure_origin_us(mono_us);
        let mut pts = self
            .pauses
            .adjust_for_pauses_us(mono_us)
            .saturating_sub(origin)
            .max(0);

        let last_slot = if is_video {
            &mut self.last_video_pts_us
        } else {
            &mut self.last_audio_pts_us
        };

        if let Some(prev) = *last_slot {
            if pts <= prev {
                pts = prev.saturating_add(1);
            }
        }
        *last_slot = Some(pts);
        pts
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pause_intervals_subtract_cleanly() {
        let mut tl = PauseTimeline::new();
        assert!(!tl.is_paused());
        assert_eq!(tl.adjust_for_pauses_us(1_000_000), 1_000_000);

        assert!(tl.begin_pause(2_000_000));
        assert!(tl.is_during_pause(2_500_000));
        assert!(tl.end_pause(5_000_000)); // 3s pause
        assert!(!tl.is_during_pause(5_000_000));

        assert_eq!(tl.adjust_for_pauses_us(6_000_000), 3_000_000);
        assert_eq!(tl.total_paused_us(6_000_000), 3_000_000);
    }

    #[test]
    fn monotonic_guard_and_clock_offset() {
        let mut mapper = AvTimelineMapper::new();
        // Encoder starts at 0 while CLOCK_MONOTONIC is at 100s -> offset resolved to +100s
        let m0 = mapper.normalize_video_input_pts(0, 100_000_000);
        let m1 = mapper.normalize_video_input_pts(16_666, 100_016_666);
        assert_eq!(m0, 100_000_000);
        assert_eq!(m1, 100_016_666);

        mapper.set_origin_from_mono(m0);
        assert_eq!(mapper.finalize_muxer_pts(m0, true), 0);
        assert_eq!(mapper.finalize_muxer_pts(m1, true), 16_666);
        // Out-of-order/duplicate timestamp strictly advances by 1us
        assert_eq!(mapper.finalize_muxer_pts(m1 - 500, true), 16_667);
    }
}
