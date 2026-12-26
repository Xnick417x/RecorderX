//! Zero-allocation binary 2D draw-command encoder streamed to `RustUiView.java`.
//!
//! All multi-byte values are little-endian so Java's `ByteBuffer.order(LITTLE_ENDIAN)`
//! decodes commands in a single linear pass with zero object allocations per frame.

pub const OP_CLEAR: u8 = 1;
pub const OP_ROUND_RECT: u8 = 2;
pub const OP_GRADIENT_ROUND_RECT: u8 = 3;
pub const OP_CIRCLE: u8 = 4;
pub const OP_LINE: u8 = 5;
pub const OP_TEXT: u8 = 6;
pub const OP_CLIP_RECT: u8 = 7;
pub const OP_RESTORE_CLIP: u8 = 8;
pub const OP_RADIAL_GLOW: u8 = 9;
pub const OP_TEXT_WRAP: u8 = 10;

pub const ALIGN_LEFT: u8 = 0;
pub const ALIGN_CENTER: u8 = 1;
pub const ALIGN_RIGHT: u8 = 2;

pub const WEIGHT_REGULAR: u8 = 0;
pub const WEIGHT_BOLD: u8 = 1;
pub const WEIGHT_MONO_BOLD: u8 = 2;

/// String table IDs synced from Android localized `strings.xml` + dynamic values.
/// Keeps 100% 80-language + RTL shaping native while emitting zero per-frame string copies.
#[allow(dead_code)]
#[repr(u16)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StrId {
    AppTitle = 0,
    LiveSpec = 1,
    BtnRecordings = 2,
    BtnLang = 3,
    BtnGuide = 4,
    BtnSource = 5,

    SecAppearance = 6,
    ThemeAmoled = 7,
    ThemeFrost = 8,
    ThemeSlate = 9,
    LblAccent = 10,

    SecCapture = 11,
    LblCaptureMode = 12,
    ModeFull = 13,
    ModeApp = 14,
    ModeArea = 15,
    CropSummary = 16,
    BtnSelectArea = 17,
    LblFloatingBubble = 18,
    LblBubbleGear = 19,

    SecVideo = 20,
    LblCodec = 21,
    CodecAvc = 22,
    CodecHevc = 23,
    CodecAv1 = 24,
    CodecAv1Sw = 25,
    LblOrientation = 26,
    OrientAuto = 27,
    OrientPort = 28,
    OrientLand = 29,
    LblResolution = 30,
    ResNative = 31,
    Res4k = 32,
    Res2k = 33,
    ResFhd = 34,
    ResHd = 35,
    Res480 = 36,
    LblFps = 37,
    Fps24 = 38,
    Fps30 = 39,
    Fps60 = 40,
    Fps90 = 41,
    Fps120 = 42,
    FpsDyn = 43,
    LblBitrate = 44,
    Br4 = 45,
    Br8 = 46,
    Br12 = 47,
    Br18 = 48,
    Br24 = 49,
    Br32 = 50,
    BrDyn = 51,
    LblBitrateMode = 52,
    ModeVbr = 53,
    ModeCbr = 54,

    SecAudio = 55,
    LblAudioSource = 56,
    AudNone = 57,
    AudMic = 58,
    AudSys = 59,
    AudSysMic = 60,
    LblAudioQuality = 61,
    AqLow = 62,
    AqHigh = 63,
    AqExtreme = 64,

    SecStorage = 65,
    LblNaming = 66,
    ValNaming = 67,
    BtnEdit = 68,
    LblSaveLocation = 69,
    ValSaveLocation = 70,
    BtnChange = 71,
    BtnReset = 72,

    SecTools = 73,
    LblShizuku = 74,
    ValShizukuStatus = 75,
    BtnShizukuAction = 76,
    LblShowTouches = 77,
    LblFacecam = 78,
    ValFacecamSummary = 79,
    BtnCustomize = 80,
    LblBubbleRecMode = 81,
    BubVis = 82,
    BubHide = 83,
    BubGhost = 84,
    LblStatsOverlay = 85,

    BtnStartRecording = 86,
    BtnStopRecording = 87,
    LiveTimerText = 88,
    EngineBadge = 89,
    LblAudioMixBalance = 90,
    MixGame = 91,
    MixBalanced = 92,
    MixVoice = 93,
    LblHdrVideo = 94,
    LblCountdown = 95,
    CountdownOff = 96,
    Countdown3s = 97,
    Countdown5s = 98,
    LblStopScreenOff = 99,
    BtnAbout = 100,
    AboutTitle = 101,
    AboutVersion = 102,
    AboutBody = 103,
    AboutThanks = 104,
    AboutBtnGithub = 105,
    AboutBtnKofi = 106,
    AboutBtnClose = 107,
    UpdateTitle = 108,
    UpdateHint = 109,
    StatsOverlayNote = 110,
}

#[derive(Debug, Default)]
pub struct DrawList {
    buf: Vec<u8>,
}

impl DrawList {
    pub fn with_capacity(cap: usize) -> Self {
        Self {
            buf: Vec::with_capacity(cap),
        }
    }

    pub fn clear(&mut self) {
        self.buf.clear();
    }

    pub fn as_bytes(&self) -> &[u8] {
        &self.buf
    }

    #[inline]
    fn push_u8(&mut self, v: u8) {
        self.buf.push(v);
    }

    #[inline]
    fn push_u16(&mut self, v: u16) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    #[inline]
    fn push_u32(&mut self, v: u32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    #[inline]
    fn push_f32(&mut self, v: f32) {
        self.buf.extend_from_slice(&v.to_le_bytes());
    }

    pub fn fill_clear(&mut self, argb: u32) {
        self.push_u8(OP_CLEAR);
        self.push_u32(argb);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn round_rect(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        radius: f32,
        fill: u32,
        stroke: u32,
        stroke_w: f32,
    ) {
        self.push_u8(OP_ROUND_RECT);
        self.push_f32(x);
        self.push_f32(y);
        self.push_f32(w);
        self.push_f32(h);
        self.push_f32(radius);
        self.push_u32(fill);
        self.push_u32(stroke);
        self.push_f32(stroke_w);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn gradient_round_rect(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        radius: f32,
        top_color: u32,
        bottom_color: u32,
        stroke: u32,
        stroke_w: f32,
    ) {
        self.push_u8(OP_GRADIENT_ROUND_RECT);
        self.push_f32(x);
        self.push_f32(y);
        self.push_f32(w);
        self.push_f32(h);
        self.push_f32(radius);
        self.push_u32(top_color);
        self.push_u32(bottom_color);
        self.push_u32(stroke);
        self.push_f32(stroke_w);
    }

    pub fn circle(&mut self, cx: f32, cy: f32, r: f32, fill: u32, stroke: u32, stroke_w: f32) {
        self.push_u8(OP_CIRCLE);
        self.push_f32(cx);
        self.push_f32(cy);
        self.push_f32(r);
        self.push_u32(fill);
        self.push_u32(stroke);
        self.push_f32(stroke_w);
    }

    pub fn line(&mut self, x1: f32, y1: f32, x2: f32, y2: f32, color: u32, width: f32) {
        self.push_u8(OP_LINE);
        self.push_f32(x1);
        self.push_f32(y1);
        self.push_f32(x2);
        self.push_f32(y2);
        self.push_u32(color);
        self.push_f32(width);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn text(
        &mut self,
        x: f32,
        y: f32,
        max_w: f32,
        size_px: f32,
        color: u32,
        align: u8,
        weight: u8,
        str_id: StrId,
    ) {
        self.push_u8(OP_TEXT);
        self.push_f32(x);
        self.push_f32(y);
        self.push_f32(max_w);
        self.push_f32(size_px);
        self.push_u32(color);
        self.push_u8(align);
        self.push_u8(weight);
        self.push_u16(str_id as u16);
    }

    #[allow(clippy::too_many_arguments)]
    pub fn text_wrap(
        &mut self,
        x: f32,
        y: f32,
        max_w: f32,
        size_px: f32,
        color: u32,
        align: u8,
        weight: u8,
        str_id: StrId,
    ) {
        self.push_u8(OP_TEXT_WRAP);
        self.push_f32(x);
        self.push_f32(y);
        self.push_f32(max_w);
        self.push_f32(size_px);
        self.push_u32(color);
        self.push_u8(align);
        self.push_u8(weight);
        self.push_u16(str_id as u16);
    }

    pub fn clip_rect(&mut self, x: f32, y: f32, w: f32, h: f32) {
        self.push_u8(OP_CLIP_RECT);
        self.push_f32(x);
        self.push_f32(y);
        self.push_f32(w);
        self.push_f32(h);
    }

    pub fn restore_clip(&mut self) {
        self.push_u8(OP_RESTORE_CLIP);
    }

    pub fn radial_glow(&mut self, cx: f32, cy: f32, radius: f32, center_color: u32, edge_color: u32) {
        self.push_u8(OP_RADIAL_GLOW);
        self.push_f32(cx);
        self.push_f32(cy);
        self.push_f32(radius);
        self.push_u32(center_color);
        self.push_u32(edge_color);
    }

    /// Mirrors all horizontal coordinates and left/right text alignments in-place for RTL locales.
    pub fn mirror_horizontal(&mut self, viewport_w: f32) {
        let len = self.buf.len();
        let mut p = 0usize;
        while p < len {
            let op = self.buf[p];
            p += 1;
            match op {
                OP_CLEAR => p += 4,
                OP_ROUND_RECT => {
                    if p + 32 > len {
                        break;
                    }
                    let x = read_f32(&self.buf, p);
                    let w = read_f32(&self.buf, p + 8);
                    write_f32(&mut self.buf, p, viewport_w - (x + w));
                    p += 32;
                }
                OP_GRADIENT_ROUND_RECT => {
                    if p + 36 > len {
                        break;
                    }
                    let x = read_f32(&self.buf, p);
                    let w = read_f32(&self.buf, p + 8);
                    write_f32(&mut self.buf, p, viewport_w - (x + w));
                    p += 36;
                }
                OP_CIRCLE => {
                    if p + 24 > len {
                        break;
                    }
                    let cx = read_f32(&self.buf, p);
                    write_f32(&mut self.buf, p, viewport_w - cx);
                    p += 24;
                }
                OP_LINE => {
                    if p + 24 > len {
                        break;
                    }
                    let x1 = read_f32(&self.buf, p);
                    let x2 = read_f32(&self.buf, p + 8);
                    write_f32(&mut self.buf, p, viewport_w - x1);
                    write_f32(&mut self.buf, p + 8, viewport_w - x2);
                    p += 24;
                }
                OP_TEXT => {
                    if p + 24 > len {
                        break;
                    }
                    let x = read_f32(&self.buf, p);
                    write_f32(&mut self.buf, p, viewport_w - x);
                    let align = self.buf[p + 20];
                    self.buf[p + 20] = match align {
                        ALIGN_LEFT => ALIGN_RIGHT,
                        ALIGN_RIGHT => ALIGN_LEFT,
                        other => other,
                    };
                    p += 24;
                }
                OP_CLIP_RECT => {
                    if p + 16 > len {
                        break;
                    }
                    let x = read_f32(&self.buf, p);
                    let w = read_f32(&self.buf, p + 8);
                    write_f32(&mut self.buf, p, viewport_w - (x + w));
                    p += 16;
                }
                OP_RESTORE_CLIP => {}
                OP_RADIAL_GLOW => {
                    if p + 20 > len {
                        break;
                    }
                    let cx = read_f32(&self.buf, p);
                    write_f32(&mut self.buf, p, viewport_w - cx);
                    p += 20;
                }
                OP_TEXT_WRAP => {
                    if p + 24 > len {
                        break;
                    }
                    let x = read_f32(&self.buf, p);
                    let w = read_f32(&self.buf, p + 8);
                    write_f32(&mut self.buf, p, viewport_w - (x + w));
                    let align = self.buf[p + 20];
                    self.buf[p + 20] = match align {
                        ALIGN_LEFT => ALIGN_RIGHT,
                        ALIGN_RIGHT => ALIGN_LEFT,
                        other => other,
                    };
                    p += 24;
                }
                _ => break,
            }
        }
    }
}

#[inline]
fn read_f32(buf: &[u8], off: usize) -> f32 {
    f32::from_le_bytes([buf[off], buf[off + 1], buf[off + 2], buf[off + 3]])
}

#[inline]
fn write_f32(buf: &mut [u8], off: usize, v: f32) {
    buf[off..off + 4].copy_from_slice(&v.to_le_bytes());
}
