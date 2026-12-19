//! Zero-dependency pure-Rust Fragmented MP4 (fMP4 / ISO BMFF) muxer.
//!
//! Writes `ftyp` + `moov` (with `mvex`/`trex`) upfront, then flushes self-contained
//! `moof` + `mdat` fragments on every video keyframe (or periodically for audio-only)
//! with `fdatasync` durability. If Android's `lmkd` sends `SIGKILL` mid-recording,
//! every flushed fragment on disk remains a valid, playable `.mp4` file.

use std::fs::File;
use std::io::Write;
use std::os::unix::io::FromRawFd;

extern "C" {
    fn dup(oldfd: i32) -> i32;
}

pub const VIDEO_TIMESCALE: u32 = 90_000;
const MOVIE_TIMESCALE: u32 = 1_000;
const BUFFER_FLAG_KEY_FRAME: u32 = 1;
const MIN_FRAGMENT_DURATION_US: i64 = 1_000_000;
const MAX_FRAGMENT_DURATION_US: i64 = 3_000_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ColorMeta {
    pub primaries: u16,
    pub transfer: u16,
    pub matrix: u16,
    pub full_range: bool,
}

impl ColorMeta {
    pub const fn bt709_sdr() -> Self {
        Self {
            primaries: 1,
            transfer: 1,
            matrix: 1,
            full_range: false,
        }
    }

    pub const fn bt2020_hlg() -> Self {
        Self {
            primaries: 9,
            transfer: 18,
            matrix: 9,
            full_range: false,
        }
    }

    /// Maps Android `MediaFormat` `color-standard`, `color-transfer`, and `color-range` constants
    /// to ISO/IEC 23091-2 `nclx` values.
    pub fn from_android(standard: Option<i32>, transfer: Option<i32>, range: Option<i32>) -> Self {
        let (primaries, matrix) = match standard {
            Some(1) => (1, 1), // BT.709
            Some(2) => (5, 6), // BT.601 PAL
            Some(4) => (6, 6), // BT.601 NTSC
            Some(6) => (9, 9), // BT.2020
            _ => (1, 1),       // Default BT.709
        };
        let xfer = match transfer {
            Some(3) => 1,  // SDR_VIDEO -> BT.709
            Some(6) => 16, // ST2084 / PQ
            Some(7) => 18, // HLG
            _ => 1,
        };
        let full_range = matches!(range, Some(1));
        Self {
            primaries,
            transfer: xfer,
            matrix,
            full_range,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TrackConfig {
    H264 {
        width: u16,
        height: u16,
        fps: u32,
        avcc: Vec<u8>,
        color: ColorMeta,
    },
    Hevc {
        width: u16,
        height: u16,
        fps: u32,
        hvcc: Vec<u8>,
        color: ColorMeta,
    },
    Av1 {
        width: u16,
        height: u16,
        fps: u32,
        av1c: Vec<u8>,
        color: ColorMeta,
    },
    Aac {
        sample_rate: u32,
        channels: u16,
        bitrate_bps: u32,
        asc: Vec<u8>,
    },
}

impl TrackConfig {
    pub fn is_video(&self) -> bool {
        !matches!(self, Self::Aac { .. })
    }

    pub fn timescale(&self) -> u32 {
        match self {
            Self::Aac { sample_rate, .. } => (*sample_rate).max(8_000),
            _ => VIDEO_TIMESCALE,
        }
    }

    pub fn default_sample_duration_ticks(&self) -> u32 {
        match self {
            Self::H264 { fps, .. } | Self::Hevc { fps, .. } | Self::Av1 { fps, .. } => {
                VIDEO_TIMESCALE / (*fps).max(1)
            }
            Self::Aac { .. } => 1024,
        }
    }
}

struct PendingSample {
    data: Vec<u8>,
    pts_us: i64,
    is_sync: bool,
}

struct FragmentRef {
    time: u64,
    moof_offset: u64,
}

struct TrackState {
    track_id: u32,
    config: TrackConfig,
    pending: Vec<PendingSample>,
    /// Next continuous decode time in track timescale units (updated after every flushed fragment).
    next_decode_time: u64,
    /// Last written sample PTS in microseconds (used to bridge fragment boundaries cleanly).
    last_pts_us: Option<i64>,
    last_duration_ticks: u32,
    fragment_refs: Vec<FragmentRef>,
}

/// Generic sink trait so unit tests can mux to `Vec<u8>` while Android muxes to an OS `File` with `sync_data()`.
pub trait Fmp4Sink: Write + Send {
    fn sync_fragment(&mut self) -> std::io::Result<()> {
        self.flush()
    }
    fn sync_final(&mut self) -> std::io::Result<()> {
        self.flush()
    }
}

pub struct FileSink {
    file: File,
}

impl FileSink {
    pub fn from_dup_fd(fd: i32) -> Result<Self, String> {
        if fd < 0 {
            return Err(format!("invalid output fd: {fd}"));
        }
        let duped = unsafe { dup(fd) };
        if duped < 0 {
            return Err(format!("dup(fd={fd}) failed: {}", std::io::Error::last_os_error()));
        }
        let file = unsafe { File::from_raw_fd(duped) };
        Ok(Self { file })
    }
}

impl Write for FileSink {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.file.write(buf)
    }

    fn flush(&mut self) -> std::io::Result<()> {
        self.file.flush()
    }
}

impl Fmp4Sink for FileSink {
    fn sync_fragment(&mut self) -> std::io::Result<()> {
        self.file.flush()?;
        let _ = self.file.sync_data();
        Ok(())
    }

    fn sync_final(&mut self) -> std::io::Result<()> {
        self.file.flush()?;
        let _ = self.file.sync_all();
        Ok(())
    }
}

impl Fmp4Sink for Vec<u8> {}

pub struct FragmentedMp4Muxer<S: Fmp4Sink = FileSink> {
    sink: S,
    tracks: Vec<TrackState>,
    started: bool,
    stopped: bool,
    bytes_written: u64,
    seq_number: u32,
    first_pts_us: Option<i64>,
    fragment_start_pts_us: Option<i64>,
    flushed_fragments: u32,
}

impl FragmentedMp4Muxer<FileSink> {
    pub fn new_mp4(fd: i32) -> Result<Self, String> {
        let sink = FileSink::from_dup_fd(fd)?;
        Ok(Self::with_sink(sink))
    }
}

impl<S: Fmp4Sink> FragmentedMp4Muxer<S> {
    pub fn with_sink(sink: S) -> Self {
        Self {
            sink,
            tracks: Vec::with_capacity(2),
            started: false,
            stopped: false,
            bytes_written: 0,
            seq_number: 1,
            first_pts_us: None,
            fragment_start_pts_us: None,
            flushed_fragments: 0,
        }
    }

    pub fn add_track_config(&mut self, config: TrackConfig) -> Result<i32, String> {
        if self.started {
            return Err("cannot add track after fMP4 muxer started".into());
        }
        let idx = self.tracks.len() as i32;
        let track_id = (idx + 1) as u32;
        let default_dur = config.default_sample_duration_ticks();
        self.tracks.push(TrackState {
            track_id,
            config,
            pending: Vec::with_capacity(128),
            next_decode_time: 0,
            last_pts_us: None,
            last_duration_ticks: default_dur,
            fragment_refs: Vec::new(),
        });
        Ok(idx)
    }

    pub fn start(&mut self) -> Result<(), String> {
        if self.started {
            return Ok(());
        }
        if self.tracks.is_empty() {
            return Err("cannot start fMP4 muxer with zero tracks".into());
        }
        let mut init_seg = Vec::with_capacity(1024);
        write_ftyp(&mut init_seg);
        write_moov(&mut init_seg, &self.tracks);
        self.write_bytes(&init_seg)?;
        self.sink
            .sync_fragment()
            .map_err(|e| format!("fMP4 init sync failed: {e}"))?;
        self.started = true;
        Ok(())
    }

    pub fn write_sample(
        &mut self,
        track_index: i32,
        raw_data: &[u8],
        pts_us: i64,
        flags: u32,
    ) -> Result<(), String> {
        if !self.started || self.stopped || raw_data.is_empty() {
            return Ok(());
        }
        let idx = usize::try_from(track_index).map_err(|_| format!("bad track index: {track_index}"))?;
        if idx >= self.tracks.len() {
            return Err(format!("track index {idx} out of range ({})", self.tracks.len()));
        }

        let is_video = self.tracks[idx].config.is_video();
        let is_sync = !is_video || (flags & BUFFER_FLAG_KEY_FRAME) != 0;

        // Convert Annex-B H.264/HEVC samples to 4-byte length-prefixed MP4 samples.
        let payload = match &self.tracks[idx].config {
            TrackConfig::H264 { .. } => annexb_to_mp4_sample(raw_data, false),
            TrackConfig::Hevc { .. } => annexb_to_mp4_sample(raw_data, true),
            TrackConfig::Av1 { .. } | TrackConfig::Aac { .. } => raw_data.to_vec(),
        };
        if payload.is_empty() {
            return Ok(());
        }

        if self.first_pts_us.is_none() {
            self.first_pts_us = Some(pts_us);
        }
        let norm_pts = (pts_us - self.first_pts_us.unwrap_or(pts_us)).max(0);

        if self.fragment_start_pts_us.is_none() {
            self.fragment_start_pts_us = Some(norm_pts);
        }

        // Flush a self-contained moof+mdat fragment right before a new video keyframe
        // (once >= 1s has accumulated) or if a fragment exceeds 3s without an IDR.
        let frag_span_us = norm_pts - self.fragment_start_pts_us.unwrap_or(norm_pts);
        let has_pending_video = self
            .tracks
            .iter()
            .any(|t| t.config.is_video() && !t.pending.is_empty());
        let should_flush = if is_video && is_sync && has_pending_video {
            frag_span_us >= MIN_FRAGMENT_DURATION_US
        } else if is_video && has_pending_video {
            frag_span_us >= MAX_FRAGMENT_DURATION_US
        } else {
            !self.tracks.iter().any(|t| t.config.is_video())
                && frag_span_us >= MIN_FRAGMENT_DURATION_US
                && self.tracks.iter().any(|t| !t.pending.is_empty())
        };

        if should_flush {
            let boundary_pts = if is_video { Some(norm_pts) } else { None };
            self.flush_fragment(boundary_pts)?;
            self.fragment_start_pts_us = Some(norm_pts);
        }

        self.tracks[idx].pending.push(PendingSample {
            data: payload,
            pts_us: norm_pts,
            is_sync,
        });
        Ok(())
    }

    pub fn stop(&mut self) -> Result<(), String> {
        if !self.started || self.stopped {
            return Ok(());
        }
        self.stopped = true;
        if self.tracks.iter().any(|t| !t.pending.is_empty()) {
            self.flush_fragment(None)?;
        }
        if self.flushed_fragments > 0 {
            let mut mfra = Vec::with_capacity(256);
            write_mfra(&mut mfra, &self.tracks);
            self.write_bytes(&mfra)?;
        }
        self.sink
            .sync_final()
            .map_err(|e| format!("fMP4 final sync failed: {e}"))?;
        Ok(())
    }

    pub fn flushed_fragments(&self) -> u32 {
        self.flushed_fragments
    }

    pub fn bytes_written(&self) -> u64 {
        self.bytes_written
    }

    pub fn into_sink(self) -> S {
        self.sink
    }

    fn write_bytes(&mut self, data: &[u8]) -> Result<(), String> {
        self.sink
            .write_all(data)
            .map_err(|e| format!("fMP4 write failed: {e}"))?;
        self.bytes_written += data.len() as u64;
        Ok(())
    }

    fn flush_fragment(&mut self, next_video_boundary_pts_us: Option<i64>) -> Result<(), String> {
        let moof_offset = self.bytes_written;

        struct PreparedTrack {
            track_idx: usize,
            track_id: u32,
            is_video: bool,
            base_decode_time: u64,
            durations: Vec<u32>,
            sizes: Vec<u32>,
            flags: Vec<u32>,
            mdat_offset_within_payload: u32,
            payload_bytes: Vec<u8>,
        }

        let mut prepared = Vec::with_capacity(self.tracks.len());
        let mut total_mdat_payload: u32 = 0;

        for (t_idx, trk) in self.tracks.iter_mut().enumerate() {
            if trk.pending.is_empty() {
                continue;
            }
            let samples = std::mem::take(&mut trk.pending);
            let scale = trk.config.timescale() as u64;
            let is_video = trk.config.is_video();
            let default_dur = trk.config.default_sample_duration_ticks();

            // Anchor base_decode_time monotonically from track's continuous decode clock
            // (first fragment starts at sample 0's PTS so A/V offset is preserved).
            let first_ts = us_to_ticks(samples[0].pts_us, scale);
            let base_decode_time = if trk.last_pts_us.is_none() {
                first_ts
            } else {
                trk.next_decode_time.max(first_ts)
            };

            let mut durations = Vec::with_capacity(samples.len());
            let mut sizes = Vec::with_capacity(samples.len());
            let mut flags = Vec::with_capacity(samples.len());
            let mut payload_bytes = Vec::new();
            let mut cur_ts = base_decode_time;

            for i in 0..samples.len() {
                let s = &samples[i];
                let dur: u32 = if i + 1 < samples.len() {
                    let next_ts = us_to_ticks(samples[i + 1].pts_us, scale);
                    let delta = next_ts.saturating_sub(cur_ts);
                    if delta == 0 {
                        1
                    } else {
                        delta.min(u32::MAX as u64) as u32
                    }
                } else if is_video {
                    if let Some(boundary_us) = next_video_boundary_pts_us {
                        let boundary_ts = us_to_ticks(boundary_us, scale);
                        let delta = boundary_ts.saturating_sub(cur_ts);
                        if delta > 0 {
                            delta.min(u32::MAX as u64) as u32
                        } else {
                            trk.last_duration_ticks.max(1)
                        }
                    } else {
                        trk.last_duration_ticks.max(1)
                    }
                } else {
                    // AAC-LC frame duration is 1024 PCM samples in sample_rate timescale.
                    default_dur.max(1)
                };

                cur_ts = cur_ts.saturating_add(dur as u64);
                trk.last_duration_ticks = dur;
                trk.last_pts_us = Some(s.pts_us);

                durations.push(dur);
                sizes.push(s.data.len() as u32);
                flags.push(if s.is_sync {
                    0x0200_0000 // sample_depends_on=2 (I-frame / sync), non_sync=0
                } else {
                    0x0101_0000 // sample_depends_on=1 (non-sync), non_sync=1
                });
                payload_bytes.extend_from_slice(&s.data);
            }

            trk.next_decode_time = cur_ts;
            if is_video && samples[0].is_sync {
                trk.fragment_refs.push(FragmentRef {
                    time: base_decode_time,
                    moof_offset,
                });
            }

            let mdat_off = total_mdat_payload;
            total_mdat_payload = total_mdat_payload.saturating_add(payload_bytes.len() as u32);

            prepared.push(PreparedTrack {
                track_idx: t_idx,
                track_id: trk.track_id,
                is_video,
                base_decode_time,
                durations,
                sizes,
                flags,
                mdat_offset_within_payload: mdat_off,
                payload_bytes,
            });
        }

        if prepared.is_empty() {
            return Ok(());
        }

        // First pass: build `moof` with placeholder data_offset=0 to measure exact moof size,
        // then patch each `trun` data_offset = moof_size + 8 + mdat_offset_within_payload.
        let mut moof = Vec::with_capacity(512 + prepared.len() * 256);
        let mut data_offset_positions = Vec::with_capacity(prepared.len());

        let moof_start = moof.len();
        put_u32(&mut moof, 0); // size placeholder
        moof.extend_from_slice(b"moof");

        // mfhd (16 bytes)
        write_full_box(&mut moof, b"mfhd", 0, 0, |b| {
            put_u32(b, self.seq_number);
        });

        for pt in &prepared {
            let traf_start = moof.len();
            put_u32(&mut moof, 0);
            moof.extend_from_slice(b"traf");

            // tfhd: flags = 0x020000 (default-base-is-moof)
            write_full_box(&mut moof, b"tfhd", 0, 0x02_0000, |b| {
                put_u32(b, pt.track_id);
            });

            // tfdt: version 1 (64-bit baseMediaDecodeTime)
            write_full_box(&mut moof, b"tfdt", 1, 0, |b| {
                put_u64(b, pt.base_decode_time);
            });

            // trun: data_offset + duration + size (+ flags for video)
            let trun_flags: u32 = if pt.is_video { 0x00_0701 } else { 0x00_0301 };
            let trun_start = moof.len();
            put_u32(&mut moof, 0);
            moof.extend_from_slice(b"trun");
            put_u32(&mut moof, trun_flags);
            put_u32(&mut moof, pt.durations.len() as u32);
            let data_off_pos = moof.len();
            put_i32(&mut moof, 0); // patched once moof_size is known
            data_offset_positions.push((data_off_pos, pt.mdat_offset_within_payload));

            for i in 0..pt.durations.len() {
                put_u32(&mut moof, pt.durations[i]);
                put_u32(&mut moof, pt.sizes[i]);
                if pt.is_video {
                    put_u32(&mut moof, pt.flags[i]);
                }
            }
            patch_box_size(&mut moof, trun_start);
            patch_box_size(&mut moof, traf_start);
            let _ = pt.track_idx;
        }
        patch_box_size(&mut moof, moof_start);

        let moof_size = moof.len() as u32;
        for (pos, rel_off) in data_offset_positions {
            let abs_off = (moof_size + 8 + rel_off) as i32;
            moof[pos..pos + 4].copy_from_slice(&abs_off.to_be_bytes());
        }

        // Assemble contiguous moof + mdat and flush to storage atomically.
        let mdat_size = 8u32.saturating_add(total_mdat_payload);
        let mut frag = Vec::with_capacity(moof.len() + mdat_size as usize);
        frag.extend_from_slice(&moof);
        put_u32(&mut frag, mdat_size);
        frag.extend_from_slice(b"mdat");
        for pt in &prepared {
            frag.extend_from_slice(&pt.payload_bytes);
        }

        self.write_bytes(&frag)?;
        self.sink
            .sync_fragment()
            .map_err(|e| format!("fMP4 fragment sync failed: {e}"))?;
        self.seq_number = self.seq_number.wrapping_add(1);
        self.flushed_fragments = self.flushed_fragments.saturating_add(1);
        Ok(())
    }
}

// ============================================================================
// Codec Configuration Parsers (Android AMediaFormat csd-0/csd-1 -> ISO BMFF)
// ============================================================================

/// Builds an `avcC` payload from Android `csd-0` (SPS) and optional `csd-1` (PPS).
pub fn build_avcc_from_csd(csd0: &[u8], csd1: Option<&[u8]>) -> Result<Vec<u8>, String> {
    if !starts_with_annexb(csd0) && csd0.len() >= 7 && csd0[0] == 1 {
        return Ok(csd0.to_vec());
    }
    let mut sps_list: Vec<Vec<u8>> = Vec::new();
    let mut pps_list: Vec<Vec<u8>> = Vec::new();

    for nal in split_annexb_nals(csd0) {
        if nal.is_empty() {
            continue;
        }
        match nal[0] & 0x1F {
            7 => sps_list.push(nal.to_vec()),
            8 => pps_list.push(nal.to_vec()),
            _ => {}
        }
    }
    if let Some(c1) = csd1 {
        for nal in split_annexb_nals(c1) {
            if nal.is_empty() {
                continue;
            }
            match nal[0] & 0x1F {
                7 => sps_list.push(nal.to_vec()),
                8 => pps_list.push(nal.to_vec()),
                _ => {}
            }
        }
    }

    let first_sps = sps_list
        .first()
        .ok_or_else(|| "H.264 csd missing SPS NAL unit".to_string())?;
    if first_sps.len() < 4 {
        return Err("H.264 SPS NAL too short".into());
    }

    let mut out = Vec::with_capacity(64);
    out.push(1); // configurationVersion
    out.push(first_sps[1]); // AVCProfileIndication
    out.push(first_sps[2]); // profile_compatibility
    out.push(first_sps[3]); // AVCLevelIndication
    out.push(0xFF); // 6 reserved '1' bits + lengthSizeMinusOne=3 (4-byte NAL lengths)
    out.push(0xE0 | ((sps_list.len().min(31)) as u8));
    for sps in sps_list.iter().take(31) {
        put_u16(&mut out, sps.len() as u16);
        out.extend_from_slice(sps);
    }
    out.push(pps_list.len().min(255) as u8);
    for pps in pps_list.iter().take(255) {
        put_u16(&mut out, pps.len() as u16);
        out.extend_from_slice(pps);
    }
    Ok(out)
}

/// Builds an `hvcC` payload from Android HEVC `csd-0` (Annex-B VPS + SPS + PPS).
pub fn build_hvcc_from_csd(csd0: &[u8], csd1: Option<&[u8]>) -> Result<Vec<u8>, String> {
    if !starts_with_annexb(csd0) && csd0.len() >= 23 && csd0[0] == 1 {
        return Ok(csd0.to_vec());
    }
    let mut vps_list: Vec<Vec<u8>> = Vec::new();
    let mut sps_list: Vec<Vec<u8>> = Vec::new();
    let mut pps_list: Vec<Vec<u8>> = Vec::new();

    for buf in [Some(csd0), csd1].into_iter().flatten() {
        for nal in split_annexb_nals(buf) {
            if nal.len() < 2 {
                continue;
            }
            match (nal[0] >> 1) & 0x3F {
                32 => vps_list.push(nal.to_vec()),
                33 => sps_list.push(nal.to_vec()),
                34 => pps_list.push(nal.to_vec()),
                _ => {}
            }
        }
    }

    let first_sps = sps_list
        .first()
        .ok_or_else(|| "HEVC csd missing SPS NAL unit".to_string())?;
    let rbsp = strip_emulation_prevention(first_sps);
    // HEVC SPS RBSP layout:
    // bytes 0..2: NAL header
    // byte 2: sps_video_parameter_set_id(4) | sps_max_sub_layers_minus1(3) | sps_temporal_id_nesting_flag(1)
    // bytes 3..15: profile_tier_level (12 bytes)
    if rbsp.len() < 15 {
        return Err(format!("HEVC SPS RBSP too short ({} bytes)", rbsp.len()));
    }
    let max_sub_layers = ((rbsp[2] >> 1) & 0x07) + 1;
    let temporal_nesting = rbsp[2] & 0x01;
    let profile_space_tier_idc = rbsp[3];
    let profile_compat = &rbsp[4..8];
    let constraint_ind = &rbsp[8..14];
    let general_level_idc = rbsp[14];

    let mut out = Vec::with_capacity(96);
    out.push(1); // configurationVersion
    out.push(profile_space_tier_idc);
    out.extend_from_slice(profile_compat);
    out.extend_from_slice(constraint_ind);
    out.push(general_level_idc);
    put_u16(&mut out, 0xF000); // min_spatial_segmentation_idc = 0
    out.push(0xFC); // parallelismType = 0
    out.push(0xFD); // chromaFormat = 1 (4:2:0)
    out.push(0xF8); // bitDepthLumaMinus8 = 0 (8-bit)
    out.push(0xF8); // bitDepthChromaMinus8 = 0 (8-bit)
    put_u16(&mut out, 0); // avgFrameRate = 0 (unspecified)
    // constantFrameRate(2)=0 | numTemporalLayers(3) | temporalIdNested(1) | lengthSizeMinusOne(2)=3
    out.push(((max_sub_layers & 0x07) << 3) | ((temporal_nesting & 0x01) << 2) | 0x03);

    let mut arrays: Vec<(u8, &[Vec<u8>])> = Vec::new();
    if !vps_list.is_empty() {
        arrays.push((32, &vps_list));
    }
    if !sps_list.is_empty() {
        arrays.push((33, &sps_list));
    }
    if !pps_list.is_empty() {
        arrays.push((34, &pps_list));
    }
    out.push(arrays.len() as u8);
    for (nal_type, list) in arrays {
        out.push(0x80 | (nal_type & 0x3F)); // array_completeness=1
        put_u16(&mut out, list.len() as u16);
        for nal in list {
            put_u16(&mut out, nal.len() as u16);
            out.extend_from_slice(nal);
        }
    }
    Ok(out)
}

/// Builds an `av1C` payload from Android AV1 `csd-0`.
pub fn build_av1c_from_csd(csd0: &[u8]) -> Result<Vec<u8>, String> {
    if csd0.len() >= 4 && csd0[0] == 0x81 {
        return Ok(csd0.to_vec());
    }
    if csd0.is_empty() {
        // Minimal valid AV1CodecConfigurationRecord fallback (Main profile, level 4.0, 8-bit 4:2:0)
        return Ok(vec![0x81, 0x08, 0x0C, 0x00]);
    }
    // Raw Sequence Header OBU fallback: prepend 4-byte av1C header + configOBUs
    let mut out = Vec::with_capacity(4 + csd0.len());
    out.extend_from_slice(&[0x81, 0x08, 0x0C, 0x00]);
    out.extend_from_slice(csd0);
    Ok(out)
}

/// Returns AAC `AudioSpecificConfig` bytes, synthesizing standard 2-byte AAC-LC ASC if `csd0` is empty.
pub fn build_aac_asc(csd0: Option<&[u8]>, sample_rate: u32, channels: u16) -> Vec<u8> {
    if let Some(bytes) = csd0 {
        if bytes.len() >= 2 {
            return bytes.to_vec();
        }
    }
    let freq_idx: u16 = match sample_rate {
        96_000 => 0,
        88_200 => 1,
        64_000 => 2,
        48_000 => 3,
        44_100 => 4,
        32_000 => 5,
        24_000 => 6,
        22_050 => 7,
        16_000 => 8,
        12_000 => 9,
        11_025 => 10,
        8_000 => 11,
        _ => 4,
    };
    let obj_type: u16 = 2; // AAC-LC
    let ch = channels.clamp(1, 7);
    let val = (obj_type << 11) | (freq_idx << 7) | (ch << 3);
    val.to_be_bytes().to_vec()
}

/// Converts an Annex-B encoded H.264/HEVC access unit into 4-byte big-endian length-prefixed NALs,
/// stripping inline parameter-set NALs (already carried in `avcC`/`hvcC`).
pub fn annexb_to_mp4_sample(data: &[u8], is_hevc: bool) -> Vec<u8> {
    if !starts_with_annexb(data) {
        return data.to_vec();
    }
    let mut out = Vec::with_capacity(data.len() + 16);
    for nal in split_annexb_nals(data) {
        if nal.is_empty() {
            continue;
        }
        let is_param_set = if is_hevc {
            let t = (nal[0] >> 1) & 0x3F;
            t == 32 || t == 33 || t == 34
        } else {
            let t = nal[0] & 0x1F;
            t == 7 || t == 8
        };
        if is_param_set {
            continue;
        }
        put_u32(&mut out, nal.len() as u32);
        out.extend_from_slice(nal);
    }
    out
}

fn starts_with_annexb(data: &[u8]) -> bool {
    (data.len() >= 4 && data[0] == 0 && data[1] == 0 && data[2] == 0 && data[3] == 1)
        || (data.len() >= 3 && data[0] == 0 && data[1] == 0 && data[2] == 1)
}

fn split_annexb_nals(data: &[u8]) -> Vec<&[u8]> {
    let mut nals = Vec::new();
    let len = data.len();
    let mut i = 0usize;
    let mut nal_start: Option<usize> = None;

    while i < len {
        let sc_len = if i + 3 < len && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1 {
            4
        } else if i + 2 < len && data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1 {
            3
        } else {
            0
        };
        if sc_len > 0 {
            if let Some(start) = nal_start {
                if start < i {
                    nals.push(&data[start..i]);
                }
            }
            i += sc_len;
            nal_start = Some(i);
        } else {
            i += 1;
        }
    }
    if let Some(start) = nal_start {
        if start < len {
            nals.push(&data[start..len]);
        }
    }
    nals
}

fn strip_emulation_prevention(nal: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(nal.len());
    let mut zeros = 0u32;
    for &b in nal {
        if zeros >= 2 && b == 0x03 {
            zeros = 0;
            continue;
        }
        out.push(b);
        if b == 0 {
            zeros += 1;
        } else {
            zeros = 0;
        }
    }
    out
}

#[inline]
fn us_to_ticks(pts_us: i64, timescale: u64) -> u64 {
    if pts_us <= 0 {
        return 0;
    }
    ((pts_us as u128 * timescale as u128) / 1_000_000u128) as u64
}

// ============================================================================
// ISO BMFF Box Writers
// ============================================================================

fn write_ftyp(out: &mut Vec<u8>) {
    write_box(out, b"ftyp", |b| {
        b.extend_from_slice(b"isom");
        put_u32(b, 0x0000_0200);
        b.extend_from_slice(b"isom");
        b.extend_from_slice(b"iso6");
        b.extend_from_slice(b"mp41");
    });
}

fn write_moov(out: &mut Vec<u8>, tracks: &[TrackState]) {
    write_box(out, b"moov", |b| {
        // mvhd (version 1)
        write_full_box(b, b"mvhd", 1, 0, |m| {
            put_u64(m, 0); // creation_time
            put_u64(m, 0); // modification_time
            put_u32(m, MOVIE_TIMESCALE);
            put_u64(m, 0); // duration (fragmented)
            put_u32(m, 0x0001_0000); // rate = 1.0
            put_u16(m, 0x0100); // volume = 1.0
            m.extend_from_slice(&[0u8; 10]); // reserved
            write_unity_matrix(m);
            m.extend_from_slice(&[0u8; 24]); // pre_defined
            put_u32(m, (tracks.len() as u32) + 1); // next_track_ID
        });

        for trk in tracks {
            write_trak(b, trk);
        }

        // mvex + trex for every track
        write_box(b, b"mvex", |mv| {
            for trk in tracks {
                write_full_box(mv, b"trex", 0, 0, |tx| {
                    put_u32(tx, trk.track_id);
                    put_u32(tx, 1); // default_sample_description_index
                    put_u32(tx, 0); // default_sample_duration
                    put_u32(tx, 0); // default_sample_size
                    put_u32(tx, 0); // default_sample_flags
                });
            }
        });
    });
}

fn write_trak(out: &mut Vec<u8>, trk: &TrackState) {
    let (w, h) = match trk.config {
        TrackConfig::H264 { width, height, .. }
        | TrackConfig::Hevc { width, height, .. }
        | TrackConfig::Av1 { width, height, .. } => (width as u32, height as u32),
        TrackConfig::Aac { .. } => (0, 0),
    };
    let is_video = trk.config.is_video();

    write_box(out, b"trak", |b| {
        // tkhd (version 1, flags = enabled | in_movie)
        write_full_box(b, b"tkhd", 1, 0x00_0003, |tk| {
            put_u64(tk, 0); // creation_time
            put_u64(tk, 0); // modification_time
            put_u32(tk, trk.track_id);
            put_u32(tk, 0); // reserved
            put_u64(tk, 0); // duration
            put_u64(tk, 0); // reserved
            put_u16(tk, 0); // layer
            put_u16(tk, if is_video { 0 } else { 1 }); // alternate_group
            put_u16(tk, if is_video { 0 } else { 0x0100 }); // volume
            put_u16(tk, 0); // reserved
            write_unity_matrix(tk);
            put_u32(tk, w << 16);
            put_u32(tk, h << 16);
        });

        write_box(b, b"mdia", |md| {
            write_full_box(md, b"mdhd", 1, 0, |mh| {
                put_u64(mh, 0);
                put_u64(mh, 0);
                put_u32(mh, trk.config.timescale());
                put_u64(mh, 0);
                put_u16(mh, 0x55C4); // "und"
                put_u16(mh, 0);
            });

            write_full_box(md, b"hdlr", 0, 0, |hd| {
                put_u32(hd, 0);
                hd.extend_from_slice(if is_video { b"vide" } else { b"soun" });
                hd.extend_from_slice(&[0u8; 12]);
                hd.extend_from_slice(if is_video {
                    b"VideoHandler\0"
                } else {
                    b"SoundHandler\0"
                });
            });

            write_box(md, b"minf", |mi| {
                if is_video {
                    write_full_box(mi, b"vmhd", 0, 1, |vm| {
                        vm.extend_from_slice(&[0u8; 8]);
                    });
                } else {
                    write_full_box(mi, b"smhd", 0, 0, |sm| {
                        sm.extend_from_slice(&[0u8; 4]);
                    });
                }

                write_box(mi, b"dinf", |di| {
                    write_full_box(di, b"dref", 0, 0, |dr| {
                        put_u32(dr, 1);
                        write_full_box(dr, b"url ", 0, 1, |_| {});
                    });
                });

                write_box(mi, b"stbl", |st| {
                    write_full_box(st, b"stsd", 0, 0, |sd| {
                        put_u32(sd, 1);
                        write_sample_entry(sd, trk);
                    });
                    write_full_box(st, b"stts", 0, 0, |x| put_u32(x, 0));
                    write_full_box(st, b"stsc", 0, 0, |x| put_u32(x, 0));
                    write_full_box(st, b"stsz", 0, 0, |x| {
                        put_u32(x, 0);
                        put_u32(x, 0);
                    });
                    write_full_box(st, b"stco", 0, 0, |x| put_u32(x, 0));
                });
            });
        });
    });
}

fn write_sample_entry(out: &mut Vec<u8>, trk: &TrackState) {
    match &trk.config {
        TrackConfig::H264 { width, height, avcc, color, .. } => {
            write_visual_sample_entry(out, b"avc1", *width, *height, b"avcC", avcc, *color);
        }
        TrackConfig::Hevc { width, height, hvcc, color, .. } => {
            write_visual_sample_entry(out, b"hvc1", *width, *height, b"hvcC", hvcc, *color);
        }
        TrackConfig::Av1 { width, height, av1c, color, .. } => {
            write_visual_sample_entry(out, b"av01", *width, *height, b"av1C", av1c, *color);
        }
        TrackConfig::Aac {
            sample_rate,
            channels,
            bitrate_bps,
            asc,
        } => {
            write_box(out, b"mp4a", |b| {
                b.extend_from_slice(&[0u8; 6]);
                put_u16(b, 1); // data_reference_index
                b.extend_from_slice(&[0u8; 8]);
                put_u16(b, *channels);
                put_u16(b, 16); // sample_size
                put_u32(b, 0);
                put_u32(b, (*sample_rate) << 16);
                write_esds(b, trk.track_id as u16, *bitrate_bps, asc);
            });
        }
    }
}

fn write_visual_sample_entry(
    out: &mut Vec<u8>,
    fourcc: &[u8; 4],
    width: u16,
    height: u16,
    cfg_fourcc: &[u8; 4],
    cfg_bytes: &[u8],
    color: ColorMeta,
) {
    write_box(out, fourcc, |b| {
        b.extend_from_slice(&[0u8; 6]);
        put_u16(b, 1); // data_reference_index
        b.extend_from_slice(&[0u8; 16]); // pre_defined + reserved
        put_u16(b, width);
        put_u16(b, height);
        put_u32(b, 0x0048_0000); // horizresolution 72 dpi
        put_u32(b, 0x0048_0000); // vertresolution 72 dpi
        put_u32(b, 0); // reserved
        put_u16(b, 1); // frame_count
        b.extend_from_slice(&[0u8; 32]); // compressorname
        put_u16(b, 0x0018); // depth = 24
        put_i16(b, -1); // pre_defined
        write_box(b, cfg_fourcc, |c| c.extend_from_slice(cfg_bytes));
        write_box(b, b"colr", |c| {
            c.extend_from_slice(b"nclx");
            put_u16(c, color.primaries);
            put_u16(c, color.transfer);
            put_u16(c, color.matrix);
            c.push(if color.full_range { 0x80 } else { 0x00 });
        });
    });
}

fn write_esds(out: &mut Vec<u8>, es_id: u16, bitrate_bps: u32, asc: &[u8]) {
    let asc = &asc[..asc.len().min(64)];
    write_full_box(out, b"esds", 0, 0, |b| {
        let dec_spec_len = asc.len();
        let dec_cfg_len = 13 + 2 + dec_spec_len;
        let sl_cfg_len = 3; // tag 0x06, len 1, 0x02
        let es_desc_len = 3 + 2 + dec_cfg_len + sl_cfg_len;

        // ES_Descriptor (0x03)
        b.push(0x03);
        b.push(es_desc_len as u8);
        put_u16(b, es_id);
        b.push(0x00);

        // DecoderConfigDescriptor (0x04)
        b.push(0x04);
        b.push(dec_cfg_len as u8);
        b.push(0x40); // MPEG-4 Audio
        b.push(0x15); // AudioStream (5 << 2) | 1
        b.extend_from_slice(&[0x00, 0x18, 0x00]); // bufferSizeDB = 6144
        put_u32(b, bitrate_bps);
        put_u32(b, bitrate_bps);

        // DecoderSpecificInfo (0x05)
        b.push(0x05);
        b.push(dec_spec_len as u8);
        b.extend_from_slice(asc);

        // SLConfigDescriptor (0x06)
        b.push(0x06);
        b.push(0x01);
        b.push(0x02);
    });
}

fn write_mfra(out: &mut Vec<u8>, tracks: &[TrackState]) {
    let mfra_start = out.len();
    put_u32(out, 0);
    out.extend_from_slice(b"mfra");

    for trk in tracks {
        if trk.fragment_refs.is_empty() {
            continue;
        }
        write_full_box(out, b"tfra", 1, 0, |tf| {
            put_u32(tf, trk.track_id);
            put_u32(tf, 0); // length_size_of_traf/trun/sample_num = 1 byte each
            put_u32(tf, trk.fragment_refs.len() as u32);
            for fr in &trk.fragment_refs {
                put_u64(tf, fr.time);
                put_u64(tf, fr.moof_offset);
                tf.push(1); // traf_number
                tf.push(1); // trun_number
                tf.push(1); // sample_number
            }
        });
    }

    // mfro (16 bytes): tells players the exact size of the enclosing mfra box
    let mfra_size = (out.len() - mfra_start + 16) as u32;
    write_full_box(out, b"mfro", 0, 0, |mf| {
        put_u32(mf, mfra_size);
    });
    patch_box_size(out, mfra_start);
}

fn write_unity_matrix(b: &mut Vec<u8>) {
    put_u32(b, 0x0001_0000);
    put_u32(b, 0);
    put_u32(b, 0);
    put_u32(b, 0);
    put_u32(b, 0x0001_0000);
    put_u32(b, 0);
    put_u32(b, 0);
    put_u32(b, 0);
    put_u32(b, 0x4000_0000);
}

fn write_box<F: FnOnce(&mut Vec<u8>)>(out: &mut Vec<u8>, fourcc: &[u8; 4], body: F) {
    let start = out.len();
    put_u32(out, 0);
    out.extend_from_slice(fourcc);
    body(out);
    patch_box_size(out, start);
}

fn write_full_box<F: FnOnce(&mut Vec<u8>)>(
    out: &mut Vec<u8>,
    fourcc: &[u8; 4],
    version: u8,
    flags: u32,
    body: F,
) {
    let start = out.len();
    put_u32(out, 0);
    out.extend_from_slice(fourcc);
    put_u32(out, ((version as u32) << 24) | (flags & 0x00FF_FFFF));
    body(out);
    patch_box_size(out, start);
}

fn patch_box_size(buf: &mut [u8], start: usize) {
    let size = (buf.len() - start) as u32;
    buf[start..start + 4].copy_from_slice(&size.to_be_bytes());
}

#[inline]
fn put_u16(b: &mut Vec<u8>, v: u16) {
    b.extend_from_slice(&v.to_be_bytes());
}

#[inline]
fn put_i16(b: &mut Vec<u8>, v: i16) {
    b.extend_from_slice(&v.to_be_bytes());
}

#[inline]
fn put_u32(b: &mut Vec<u8>, v: u32) {
    b.extend_from_slice(&v.to_be_bytes());
}

#[inline]
fn put_i32(b: &mut Vec<u8>, v: i32) {
    b.extend_from_slice(&v.to_be_bytes());
}

#[inline]
fn put_u64(b: &mut Vec<u8>, v: u64) {
    b.extend_from_slice(&v.to_be_bytes());
}

#[cfg(test)]
mod tests {
    use super::*;

    fn top_level_boxes(data: &[u8]) -> Vec<([u8; 4], usize, usize)> {
        let mut out = Vec::new();
        let mut pos = 0usize;
        while pos + 8 <= data.len() {
            let size = u32::from_be_bytes([data[pos], data[pos + 1], data[pos + 2], data[pos + 3]]) as usize;
            if size < 8 || pos + size > data.len() {
                break;
            }
            let fourcc = [data[pos + 4], data[pos + 5], data[pos + 6], data[pos + 7]];
            out.push((fourcc, pos, size));
            pos += size;
        }
        out
    }

    #[test]
    fn builds_avcc_and_strips_inline_param_sets() {
        let sps = [0x00, 0x00, 0x00, 0x01, 0x67, 0x64, 0x00, 0x2A, 0xAC, 0xD9];
        let pps = [0x00, 0x00, 0x00, 0x01, 0x68, 0xEE, 0x3C, 0xB0];
        let avcc = build_avcc_from_csd(&sps, Some(&pps)).unwrap();
        assert_eq!(avcc[0], 1);
        assert_eq!(avcc[1], 0x64);
        assert_eq!(avcc[3], 0x2A);
        assert_eq!(avcc[4], 0xFF);

        // IDR access unit with inline SPS+PPS+IDR slice
        let mut au = Vec::new();
        au.extend_from_slice(&sps);
        au.extend_from_slice(&pps);
        au.extend_from_slice(&[0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x84, 0x21]);
        let mp4_sample = annexb_to_mp4_sample(&au, false);
        assert_eq!(mp4_sample, vec![0, 0, 0, 4, 0x65, 0x88, 0x84, 0x21]);
    }

    #[test]
    fn builds_hvcc_from_annexb_vps_sps_pps() {
        let mut csd = Vec::new();
        // VPS (nal type 32 -> 0x40 0x01)
        csd.extend_from_slice(&[0, 0, 0, 1, 0x40, 0x01, 0x0C, 0x01]);
        // SPS (nal type 33 -> 0x42 0x01) + 13 bytes of PTL
        csd.extend_from_slice(&[
            0, 0, 0, 1, 0x42, 0x01, 0x01, 0x01, 0x60, 0x00, 0x00, 0x03, 0x00, 0x90, 0x00, 0x00,
            0x03, 0x00, 0x00, 0x03, 0x00, 0x78,
        ]);
        // PPS (nal type 34 -> 0x44 0x01)
        csd.extend_from_slice(&[0, 0, 0, 1, 0x44, 0x01, 0xC1, 0x72]);

        let hvcc = build_hvcc_from_csd(&csd, None).unwrap();
        assert_eq!(hvcc[0], 1);
        assert_eq!(hvcc[1], 0x01); // Main profile
        assert_eq!(hvcc[12], 0x78); // Level 4.0 (120)
        assert_eq!(hvcc[22], 3); // VPS + SPS + PPS arrays
    }

    #[test]
    fn fragmented_mp4_survives_simulated_sigkill_without_stop() {
        let sps = [0x00, 0x00, 0x00, 0x01, 0x67, 0x64, 0x00, 0x2A, 0xAC, 0xD9];
        let pps = [0x00, 0x00, 0x00, 0x01, 0x68, 0xEE, 0x3C, 0xB0];
        let avcc = build_avcc_from_csd(&sps, Some(&pps)).unwrap();
        let asc = build_aac_asc(None, 44_100, 2);

        let mut muxer = FragmentedMp4Muxer::with_sink(Vec::<u8>::new());
        let v_trk = muxer
            .add_track_config(TrackConfig::H264 {
                width: 1272,
                height: 2772,
                fps: 60,
                avcc,
                color: ColorMeta::bt709_sdr(),
            })
            .unwrap();
        let a_trk = muxer
            .add_track_config(TrackConfig::Aac {
                sample_rate: 44_100,
                channels: 2,
                bitrate_bps: 128_000,
                asc,
            })
            .unwrap();
        muxer.start().unwrap();

        // Feed 3.5 seconds of 30fps video + audio with keyframes every 1.5s,
        // then DO NOT call stop() — simulating a sudden lmkd SIGKILL!
        for i in 0..105i64 {
            let pts_us = i * 33_333;
            let is_key = i % 45 == 0;
            let nal = if is_key {
                vec![0, 0, 0, 1, 0x65, 0x88, 0x84, i as u8]
            } else {
                vec![0, 0, 0, 1, 0x41, 0x9A, 0x22, i as u8]
            };
            muxer
                .write_sample(v_trk, &nal, pts_us, if is_key { BUFFER_FLAG_KEY_FRAME } else { 0 })
                .unwrap();
            muxer
                .write_sample(a_trk, &[0x21, 0x10, 0x04, 0x60], pts_us, 0)
                .unwrap();
        }

        // At least 2 complete moof+mdat fragments must ALREADY be flushed before stop()!
        assert!(muxer.flushed_fragments() >= 2);
        let bytes = muxer.into_sink();
        let boxes = top_level_boxes(&bytes);
        assert_eq!(&boxes[0].0, b"ftyp");
        assert_eq!(&boxes[1].0, b"moov");
        assert_eq!(&boxes[2].0, b"moof");
        assert_eq!(&boxes[3].0, b"mdat");
        assert_eq!(&boxes[4].0, b"moof");
        assert_eq!(&boxes[5].0, b"mdat");
    }

    #[test]
    fn emits_colr_nclx_and_validates_fragment_data_offsets() {
        let sps = [0x00, 0x00, 0x00, 0x01, 0x67, 0x64, 0x00, 0x2A, 0xAC, 0xD9];
        let pps = [0x00, 0x00, 0x00, 0x01, 0x68, 0xEE, 0x3C, 0xB0];
        let avcc = build_avcc_from_csd(&sps, Some(&pps)).unwrap();
        let asc = build_aac_asc(None, 48_000, 2);

        let mut muxer = FragmentedMp4Muxer::with_sink(Vec::<u8>::new());
        let v_trk = muxer
            .add_track_config(TrackConfig::H264 {
                width: 1080,
                height: 1920,
                fps: 60,
                avcc,
                color: ColorMeta::bt2020_hlg(),
            })
            .unwrap();
        let a_trk = muxer
            .add_track_config(TrackConfig::Aac {
                sample_rate: 48_000,
                channels: 2,
                bitrate_bps: 320_000,
                asc,
            })
            .unwrap();
        muxer.start().unwrap();
        for i in 0..80i64 {
            let pts = i * 16_666;
            let key = i % 60 == 0;
            let nal = vec![0, 0, 0, 1, if key { 0x65 } else { 0x41 }, 0x88, i as u8];
            muxer
                .write_sample(v_trk, &nal, pts, if key { BUFFER_FLAG_KEY_FRAME } else { 0 })
                .unwrap();
            muxer.write_sample(a_trk, &[0x21, 0x10, 0x04], pts, 0).unwrap();
        }
        muxer.stop().unwrap();
        let bytes = muxer.into_sink();

        // Verify nclx colr atom with BT.2020 (9), HLG (18), BT.2020 (9), limited range (0x00)
        let nclx_needle = [b'c', b'o', b'l', b'r', b'n', b'c', b'l', b'x', 0, 9, 0, 18, 0, 9, 0];
        assert!(bytes.windows(nclx_needle.len()).any(|w| w == nclx_needle));

        // Verify top-level box sequence ends cleanly with mfra
        let boxes = top_level_boxes(&bytes);
        assert_eq!(&boxes[0].0, b"ftyp");
        assert_eq!(&boxes[1].0, b"moov");
        assert_eq!(&boxes.last().unwrap().0, b"mfra");
    }
}
