//! Bounded asynchronous muxer coordinator ported from `RecordingSession.java`.
//!
//! Responsibilities:
//! - Buffers encoded video and audio samples until both tracks are registered (or audio is
//!   abandoned / times out after `MUXER_AUDIO_WAIT_TIMEOUT_MS`), preventing broken MP4 headers.
//! - Trims leading non-keyframe video packets if a later keyframe exists in the pending buffer.
//! - Establishes a unified monotonic `origin_us` across video & audio and interleaves flushed
//!   samples in presentation-time order.
//! - Enforces backpressure caps (`MAX_MUXER_QUEUE_BYTES`, `MAX_MUXER_QUEUE_ITEMS`).

use std::collections::VecDeque;

use crate::timeline::AvTimelineMapper;

pub const MAX_PENDING_VIDEO_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_PENDING_AUDIO_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_MUXER_QUEUE_BYTES: usize = 24 * 1024 * 1024;
pub const MAX_MUXER_QUEUE_ITEMS: usize = 600;
pub const MUXER_AUDIO_WAIT_TIMEOUT_MS: u64 = 2_000;

/// Matches Android `AMEDIACODEC_BUFFER_FLAG_KEY_FRAME` / `MediaCodec.BUFFER_FLAG_KEY_FRAME`.
pub const BUFFER_FLAG_KEY_FRAME: u32 = 1;
pub const BUFFER_FLAG_CODEC_CONFIG: u32 = 2;
pub const BUFFER_FLAG_END_OF_STREAM: u32 = 4;

#[derive(Debug, Clone)]
pub struct EncodedSample {
    pub is_video: bool,
    pub data: Vec<u8>,
    pub pts_us: i64,
    pub flags: u32,
}

impl EncodedSample {
    #[inline]
    pub fn is_key_frame(&self) -> bool {
        (self.flags & BUFFER_FLAG_KEY_FRAME) != 0
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StartDecision {
    NotReady,
    StartMuxer { request_video_sync_frame: bool },
}

pub struct MuxerCoordinator {
    pub expect_audio: bool,
    pub video_track_index: Option<i32>,
    pub audio_track_index: Option<i32>,
    pub audio_abandoned: bool,
    pub muxer_started: bool,
    pub timeline: AvTimelineMapper,

    pending_video: VecDeque<EncodedSample>,
    pending_audio: VecDeque<EncodedSample>,
    write_queue: VecDeque<EncodedSample>,

    pending_video_bytes: usize,
    pending_audio_bytes: usize,
    write_queue_bytes: usize,
}

impl MuxerCoordinator {
    pub fn new(expect_audio: bool) -> Self {
        Self {
            expect_audio,
            video_track_index: None,
            audio_track_index: None,
            audio_abandoned: !expect_audio,
            muxer_started: false,
            timeline: AvTimelineMapper::new(),
            pending_video: VecDeque::new(),
            pending_audio: VecDeque::new(),
            write_queue: VecDeque::new(),
            pending_video_bytes: 0,
            pending_audio_bytes: 0,
            write_queue_bytes: 0,
        }
    }

    pub fn is_write_queue_full(&self, incoming_bytes: usize) -> bool {
        self.write_queue.len() >= MAX_MUXER_QUEUE_ITEMS
            || self.write_queue_bytes.saturating_add(incoming_bytes) > MAX_MUXER_QUEUE_BYTES
    }

    pub fn can_start_muxer(&self, elapsed_wait_ms: u64) -> bool {
        if self.muxer_started || self.video_track_index.is_none() {
            return false;
        }
        if !self.expect_audio || self.audio_abandoned || self.audio_track_index.is_some() {
            return true;
        }
        elapsed_wait_ms >= MUXER_AUDIO_WAIT_TIMEOUT_MS
    }

    /// Marks the muxer as started, trims leading non-keyframe video packets, establishes
    /// the unified timeline origin, and flushes all pending samples in PTS order.
    pub fn commit_muxer_started(&mut self) -> StartDecision {
        if self.muxer_started || self.video_track_index.is_none() {
            return StartDecision::NotReady;
        }
        self.muxer_started = true;
        if self.audio_track_index.is_none() {
            self.audio_abandoned = true;
            self.pending_audio.clear();
            self.pending_audio_bytes = 0;
        }

        self.trim_leading_non_keyframes();

        // Pick earliest pending monotonic timestamp as origin_us
        let earliest = match (self.pending_video.front(), self.pending_audio.front()) {
            (Some(v), Some(a)) => Some(v.pts_us.min(a.pts_us)),
            (Some(v), None) => Some(v.pts_us),
            (None, Some(a)) => Some(a.pts_us),
            (None, None) => None,
        };
        if let Some(t0) = earliest {
            self.timeline.set_origin_from_mono(t0);
        }

        let first_video_is_key = self
            .pending_video
            .front()
            .map(EncodedSample::is_key_frame)
            .unwrap_or(false);

        while !self.pending_video.is_empty() || !self.pending_audio.is_empty() {
            let take_video = match (self.pending_video.front(), self.pending_audio.front()) {
                (Some(_), None) => true,
                (None, Some(_)) => false,
                (Some(v), Some(a)) => v.pts_us <= a.pts_us,
                (None, None) => break,
            };
            if take_video {
                if let Some(s) = self.pending_video.pop_front() {
                    self.pending_video_bytes = self.pending_video_bytes.saturating_sub(s.data.len());
                    self.enqueue_normalized_to_writer(s);
                }
            } else if let Some(s) = self.pending_audio.pop_front() {
                self.pending_audio_bytes = self.pending_audio_bytes.saturating_sub(s.data.len());
                self.enqueue_normalized_to_writer(s);
            }
        }

        StartDecision::StartMuxer {
            request_video_sync_frame: !first_video_is_key,
        }
    }

    pub fn push_sample(&mut self, sample: EncodedSample) {
        if sample.data.is_empty() {
            return;
        }
        if self.muxer_started {
            let track_ok = if sample.is_video {
                self.video_track_index.is_some()
            } else {
                self.audio_track_index.is_some()
            };
            if track_ok {
                self.enqueue_normalized_to_writer(sample);
            }
            return;
        }

        if sample.is_video {
            let size = sample.data.len();
            self.pending_video.push_back(sample);
            self.pending_video_bytes = self.pending_video_bytes.saturating_add(size);
            while self.pending_video_bytes > MAX_PENDING_VIDEO_BYTES && self.pending_video.len() > 1 {
                if let Some(dropped) = self.pending_video.pop_front() {
                    self.pending_video_bytes =
                        self.pending_video_bytes.saturating_sub(dropped.data.len());
                }
            }
        } else if !self.audio_abandoned {
            let size = sample.data.len();
            self.pending_audio.push_back(sample);
            self.pending_audio_bytes = self.pending_audio_bytes.saturating_add(size);
            while self.pending_audio_bytes > MAX_PENDING_AUDIO_BYTES && self.pending_audio.len() > 1 {
                if let Some(dropped) = self.pending_audio.pop_front() {
                    self.pending_audio_bytes =
                        self.pending_audio_bytes.saturating_sub(dropped.data.len());
                }
            }
        }
    }

    pub fn pop_write_sample(&mut self) -> Option<EncodedSample> {
        let s = self.write_queue.pop_front()?;
        self.write_queue_bytes = self.write_queue_bytes.saturating_sub(s.data.len());
        Some(s)
    }

    pub fn write_queue_len(&self) -> usize {
        self.write_queue.len()
    }

    pub fn clear_write_queue(&mut self) {
        self.write_queue.clear();
        self.write_queue_bytes = 0;
    }

    fn trim_leading_non_keyframes(&mut self) {
        if self.pending_video.is_empty() {
            return;
        }
        if self.pending_video.front().map(EncodedSample::is_key_frame).unwrap_or(false) {
            return;
        }
        if !self.pending_video.iter().any(EncodedSample::is_key_frame) {
            return;
        }
        while let Some(front) = self.pending_video.front() {
            if front.is_key_frame() {
                break;
            }
            if let Some(dropped) = self.pending_video.pop_front() {
                self.pending_video_bytes =
                    self.pending_video_bytes.saturating_sub(dropped.data.len());
            }
        }
    }

    fn enqueue_normalized_to_writer(&mut self, mut sample: EncodedSample) {
        sample.pts_us = self
            .timeline
            .finalize_muxer_pts(sample.pts_us, sample.is_video);
        self.write_queue_bytes = self.write_queue_bytes.saturating_add(sample.data.len());
        self.write_queue.push_back(sample);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(is_video: bool, pts_us: i64, key: bool) -> EncodedSample {
        EncodedSample {
            is_video,
            data: vec![1, 2, 3, 4],
            pts_us,
            flags: if key { BUFFER_FLAG_KEY_FRAME } else { 0 },
        }
    }

    #[test]
    fn deferred_start_trims_non_keyframes_and_interleaves() {
        let mut c = MuxerCoordinator::new(true);
        c.video_track_index = Some(0);
        // Audio track not ready yet -> cannot start at 100ms
        assert!(!c.can_start_muxer(100));

        c.push_sample(sample(true, 1_000_000, false)); // dropped non-keyframe
        c.push_sample(sample(true, 1_016_666, true)); // first keyframe
        c.push_sample(sample(false, 1_005_000, false)); // audio arrives earlier

        c.audio_track_index = Some(1);
        assert!(c.can_start_muxer(100));

        let decision = c.commit_muxer_started();
        assert_eq!(
            decision,
            StartDecision::StartMuxer {
                request_video_sync_frame: false
            }
        );

        // Audio at 1_005_000 becomes origin (0), video keyframe at 1_016_666 becomes 11_666
        let s0 = c.pop_write_sample().unwrap();
        assert!(!s0.is_video);
        assert_eq!(s0.pts_us, 0);

        let s1 = c.pop_write_sample().unwrap();
        assert!(s1.is_video);
        assert!(s1.is_key_frame());
        assert_eq!(s1.pts_us, 11_666);
        assert!(c.pop_write_sample().is_none());
    }

    #[test]
    fn audio_timeout_starts_video_only() {
        let mut c = MuxerCoordinator::new(true);
        c.video_track_index = Some(0);
        c.push_sample(sample(true, 5_000_000, true));
        assert!(!c.can_start_muxer(1_999));
        assert!(c.can_start_muxer(2_000));
        c.commit_muxer_started();
        assert!(c.audio_abandoned);
        assert_eq!(c.write_queue_len(), 1);
    }
}
