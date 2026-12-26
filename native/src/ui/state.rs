//! Complete UI state, touch physics, and semantic action outputs for the Rust UI.

use crate::ui::theme::UiTheme;

/// Touch event actions matching Android `MotionEvent.ACTION_*`.
pub const TOUCH_DOWN: i32 = 0;
pub const TOUCH_UP: i32 = 1;
pub const TOUCH_MOVE: i32 = 2;
pub const TOUCH_CANCEL: i32 = 3;

/// Semantic UI actions returned to the tiny Java OS shell as `(action_id, arg)` pairs.
#[repr(i32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UiActionId {
    SetCodec = 1,
    SetOrientation = 2,
    SetResolution = 3,
    SetFps = 4,
    SetBitrate = 5,
    SetBitrateMode = 6,
    SetAudioSource = 7,
    SetAudioQuality = 8,
    SetFloatingBubble = 9,
    SetBubbleGear = 10,
    SetBubbleRecMode = 11,
    SetShowTouches = 12,
    SetStatsOverlay = 13,
    SetCaptureMode = 14,
    SetTheme = 15,
    SetAccent = 16,
    TapRecordStop = 17,
    TapSelectArea = 18,
    TapShizukuAction = 19,
    TapFacecamCustomize = 20,
    TapChangeSaveLocation = 21,
    TapResetSaveLocation = 22,
    TapEditNamingTemplate = 23,
    TapOpenRecordings = 24,
    TapLanguage = 25,
    TapGuide = 26,
    TapSource = 27,
    SetAudioMixBalance = 28,
    SetHdrEnabled = 29,
    SetCountdown = 30,
    SetStopOnScreenOff = 31,
    TapAboutGithub = 32,
    TapAboutKofi = 33,
    TapUpdate = 34,
    DismissUpdate = 35,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct UiAction {
    pub id: UiActionId,
    pub arg: i32,
}

/// Interactive control target recorded during the Rust layout pass for 1:1 hit-testing.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ControlId {
    BtnRecordings,
    BtnLang,
    BtnAbout,
    BtnGuide,
    BtnSource,
    AboutBackdrop,
    AboutCard,
    BtnAboutGithub,
    BtnAboutKofi,
    BtnAboutClose,
    BtnUpdate,
    BtnUpdateClose,
    ThemeCard(i32),
    AccentSwatch(i32),
    CaptureModeSeg,
    BtnSelectArea,
    SwitchFloatingBubble,
    SwitchBubbleGear,
    CodecSeg,
    OrientationSeg,
    ResolutionSlider,
    FpsSlider,
    BitrateSlider,
    BitrateModeSeg,
    AudioSourceSeg,
    AudioQualitySeg,
    AudioMixBalanceSeg,
    SwitchHdrVideo,
    RowEditNaming,
    BtnChangeSave,
    BtnResetSave,
    BtnShizuku,
    SwitchShowTouches,
    BtnCustomizeFacecam,
    BubbleRecModeSeg,
    SwitchStatsOverlay,
    BtnRecordStop,
    CountdownSeg,
    SwitchStopScreenOff,
}

#[derive(Debug, Clone, Copy)]
pub struct HitBox {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    pub id: ControlId,
    /// Number of discrete stops for segmented bars / sliders (0 for buttons/switches).
    pub stops: i32,
    /// Whether this control lives in the pinned header/dock (immune to scroll clip).
    pub pinned: bool,
}

impl HitBox {
    #[inline]
    pub fn contains(&self, px: f32, py: f32) -> bool {
        px >= self.x && px <= (self.x + self.w) && py >= self.y && py <= (self.y + self.h)
    }

    #[inline]
    pub fn stop_for_x(&self, px: f32, rtl: bool) -> i32 {
        if self.stops <= 1 || self.w <= 1.0 {
            return 0;
        }
        let mut frac = ((px - self.x) / self.w).clamp(0.0, 1.0);
        if rtl {
            frac = 1.0 - frac;
        }
        let idx = (frac * (self.stops - 1) as f32).round() as i32;
        idx.clamp(0, self.stops - 1)
    }

    #[inline]
    pub fn segment_for_x(&self, px: f32, rtl: bool) -> i32 {
        if self.stops <= 1 || self.w <= 1.0 {
            return 0;
        }
        let mut frac = ((px - self.x) / self.w).clamp(0.0, 0.9999);
        if rtl {
            frac = (1.0 - frac).clamp(0.0, 0.9999);
        }
        let idx = (frac * (self.stops as f32)).floor() as i32;
        idx.clamp(0, self.stops - 1)
    }
}

impl ControlId {
    /// Stable positive integer ID for Android TalkBack `ExploreByTouchHelper` virtual views.
    pub fn a11y_id(self) -> i32 {
        match self {
            Self::BtnRecordings => 1,
            Self::BtnLang => 2,
            Self::BtnGuide => 3,
            Self::BtnSource => 4,
            Self::BtnAbout => 5,
            Self::ThemeCard(i) => 10 + i.clamp(0, 9),
            Self::AccentSwatch(i) => 20 + i.clamp(0, 19),
            Self::CaptureModeSeg => 40,
            Self::BtnSelectArea => 41,
            Self::SwitchFloatingBubble => 42,
            Self::SwitchBubbleGear => 43,
            Self::CodecSeg => 44,
            Self::OrientationSeg => 45,
            Self::ResolutionSlider => 46,
            Self::FpsSlider => 47,
            Self::BitrateSlider => 48,
            Self::BitrateModeSeg => 49,
            Self::SwitchHdrVideo => 50,
            Self::AudioSourceSeg => 51,
            Self::AudioQualitySeg => 52,
            Self::AudioMixBalanceSeg => 53,
            Self::RowEditNaming => 54,
            Self::BtnChangeSave => 55,
            Self::BtnResetSave => 56,
            Self::BtnShizuku => 57,
            Self::SwitchShowTouches => 58,
            Self::BtnCustomizeFacecam => 59,
            Self::BubbleRecModeSeg => 60,
            Self::SwitchStatsOverlay => 61,
            Self::BtnRecordStop => 62,
            Self::CountdownSeg => 63,
            Self::SwitchStopScreenOff => 64,
            Self::AboutBackdrop => 65,
            Self::AboutCard => 66,
            Self::BtnAboutGithub => 67,
            Self::BtnAboutKofi => 68,
            Self::BtnAboutClose => 69,
            Self::BtnUpdate => 70,
            Self::BtnUpdateClose => 71,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GestureMode {
    Idle,
    Pressed,
    Scrolling,
    DraggingSlider(ControlId, i32),
}

#[derive(Debug, Clone)]
pub struct UiSettingsSnapshot {
    pub codec: i32,
    pub orientation: i32,
    pub resolution: i32,
    pub fps: i32,
    pub bitrate: i32,
    pub bitrate_mode: i32,
    pub audio_source: i32,
    pub audio_quality: i32,
    pub floating_bubble: bool,
    pub bubble_gear: bool,
    pub bubble_rec_mode: i32,
    pub show_touches: bool,
    pub stats_overlay: bool,
    pub capture_mode: i32,
    pub has_custom_save: bool,
    pub is_recording: bool,
    pub theme: UiTheme,
    pub accent_idx: i32,
    pub is_rtl: bool,
    pub audio_mix_balance: i32,
    pub hdr_enabled: bool,
    pub countdown_mode: i32,
    pub stop_on_screen_off: bool,
    pub update_available: bool,
}

impl Default for UiSettingsSnapshot {
    fn default() -> Self {
        Self {
            codec: 0,
            orientation: 1,
            resolution: 0,
            fps: 2,
            bitrate: 2,
            bitrate_mode: 0,
            audio_source: 2,
            audio_quality: 1,
            floating_bubble: false,
            bubble_gear: true,
            bubble_rec_mode: 0,
            show_touches: false,
            stats_overlay: false,
            capture_mode: 0,
            has_custom_save: false,
            is_recording: false,
            theme: UiTheme::Amoled,
            accent_idx: 6,
            is_rtl: false,
            audio_mix_balance: 0,
            hdr_enabled: false,
            countdown_mode: 0,
            stop_on_screen_off: false,
            update_available: false,
        }
    }
}

impl UiSettingsSnapshot {
    /// Parses the flat `int[]` synced from Java `MainActivity` (18 required + 3 optional).
    pub fn apply_ints(&mut self, arr: &[i32]) {
        if arr.len() < 18 {
            return;
        }
        self.codec = arr[0].clamp(0, 3);
        self.orientation = arr[1].clamp(0, 2);
        self.resolution = arr[2].clamp(0, 5);
        self.fps = arr[3].clamp(0, 5);
        self.bitrate = arr[4].clamp(0, 6);
        self.bitrate_mode = arr[5].clamp(0, 1);
        self.audio_source = arr[6].clamp(0, 3);
        self.audio_quality = arr[7].clamp(0, 2);
        self.floating_bubble = arr[8] != 0;
        self.bubble_gear = arr[9] != 0;
        self.bubble_rec_mode = arr[10].clamp(0, 2);
        self.show_touches = arr[11] != 0;
        self.stats_overlay = arr[12] != 0;
        self.capture_mode = arr[13].clamp(0, 2);
        self.has_custom_save = arr[14] != 0;
        self.is_recording = arr[15] != 0;
        self.theme = UiTheme::from_index(arr[16]);
        self.accent_idx = arr[17].clamp(0, 11);
        if arr.len() >= 19 {
            self.is_rtl = arr[18] != 0;
        }
        if arr.len() >= 20 {
            self.audio_mix_balance = arr[19].clamp(0, 2);
        }
        if arr.len() >= 21 {
            self.hdr_enabled = arr[20] != 0;
        }
        if arr.len() >= 22 {
            self.countdown_mode = arr[21].clamp(0, 2);
        }
        if arr.len() >= 23 {
            self.stop_on_screen_off = arr[22] != 0;
        }
        if arr.len() >= 24 {
            self.update_available = arr[23] != 0;
        }
    }
}

pub struct UiEngine {
    pub width: f32,
    pub height: f32,
    pub density: f32,
    pub top_inset: f32,
    pub bottom_inset: f32,

    pub settings: UiSettingsSnapshot,

    pub scroll_y: f32,
    pub max_scroll_y: f32,
    pub scroll_vel: f32,

    pub body_top: f32,
    pub body_bottom: f32,

    pub gesture: GestureMode,
    pub down_x: f32,
    pub down_y: f32,
    pub last_y: f32,
    pub last_event_ms: i64,
    pub pressed_control: Option<ControlId>,

    pub pulse_phase: f32,
    pub about_open: bool,
    pub about_body_h: f32,
    pub about_thanks_h: f32,
    pub overlay_note_h: f32,
    pub hit_boxes: Vec<HitBox>,
    pub draw_list: crate::ui::commands::DrawList,
}

impl UiEngine {
    pub fn new() -> Self {
        Self {
            width: 1080.0,
            height: 2400.0,
            density: 3.0,
            top_inset: 90.0,
            bottom_inset: 60.0,
            settings: UiSettingsSnapshot::default(),
            scroll_y: 0.0,
            max_scroll_y: 0.0,
            scroll_vel: 0.0,
            body_top: 300.0,
            body_bottom: 2100.0,
            gesture: GestureMode::Idle,
            down_x: 0.0,
            down_y: 0.0,
            last_y: 0.0,
            last_event_ms: 0,
            pressed_control: None,
            pulse_phase: 0.0,
            about_open: false,
            about_body_h: 0.0,
            about_thanks_h: 0.0,
            overlay_note_h: 0.0,
            hit_boxes: Vec::with_capacity(64),
            draw_list: crate::ui::commands::DrawList::with_capacity(16_384),
        }
    }

    pub fn set_viewport(&mut self, w: f32, h: f32, density: f32, top_inset: f32, bottom_inset: f32) {
        self.width = w.max(1.0);
        self.height = h.max(1.0);
        self.density = density.clamp(1.0, 5.0);
        self.top_inset = top_inset.max(0.0);
        self.bottom_inset = bottom_inset.max(0.0);
    }

    #[inline]
    pub fn dp(&self, v: f32) -> f32 {
        v * self.density
    }

    /// Advances scroll momentum, overscroll spring, and recording pulse animation.
    /// Returns `true` if another animation frame should be scheduled.
    pub fn tick(&mut self, dt_ms: f32) -> bool {
        let dt = (dt_ms / 1000.0).clamp(0.0, 0.05);
        let mut animating = false;

        if self.settings.is_recording {
            self.pulse_phase = (self.pulse_phase + dt * 2.4) % std::f32::consts::TAU;
            animating = true;
        } else {
            self.pulse_phase = 0.0;
        }

        if self.gesture == GestureMode::Idle {
            if self.scroll_vel.abs() > 15.0 {
                self.scroll_y += self.scroll_vel * dt;
                self.scroll_vel *= (-dt * 5.2).exp();
                animating = true;
            } else {
                self.scroll_vel = 0.0;
            }

            // Smooth spring clamp back to [0, max_scroll_y]
            let target = self.scroll_y.clamp(0.0, self.max_scroll_y);
            let diff = target - self.scroll_y;
            if diff.abs() > 0.5 {
                self.scroll_y += diff * (dt * 18.0).min(1.0);
                self.scroll_vel *= 0.65;
                animating = true;
            } else {
                self.scroll_y = target;
            }
        }

        animating
    }

    pub fn dismiss_modal(&mut self) -> bool {
        if self.about_open {
            self.about_open = false;
            self.gesture = GestureMode::Idle;
            self.pressed_control = None;
            true
        } else {
            false
        }
    }

    fn hit_test(&self, x: f32, y: f32) -> Option<HitBox> {
        if self.about_open {
            for hb in self.hit_boxes.iter().rev() {
                if is_modal_control(hb.id) && hb.contains(x, y) {
                    return Some(*hb);
                }
            }
            return None;
        }
        // Pinned header/dock controls always win over scrolled body controls behind them
        for hb in self.hit_boxes.iter().rev() {
            if hb.pinned && hb.contains(x, y) {
                return Some(*hb);
            }
        }
        if y < self.body_top || y > self.body_bottom {
            return None;
        }
        for hb in self.hit_boxes.iter().rev() {
            if !hb.pinned && hb.contains(x, y) {
                return Some(*hb);
            }
        }
        None
    }

    pub fn handle_touch(
        &mut self,
        action: i32,
        x: f32,
        y: f32,
        event_time_ms: i64,
    ) -> Vec<UiAction> {
        let mut actions = Vec::new();
        let slop = self.dp(10.0);

        match action {
            TOUCH_DOWN => {
                self.down_x = x;
                self.down_y = y;
                self.last_y = y;
                self.last_event_ms = event_time_ms;
                self.scroll_vel = 0.0;
                self.gesture = GestureMode::Pressed;
                self.pressed_control = self.hit_test(x, y).map(|hb| hb.id);
            }
            TOUCH_MOVE => {
                let dx = x - self.down_x;
                let dy = y - self.down_y;
                let step_dy = y - self.last_y;
                let dt_ms = (event_time_ms - self.last_event_ms).max(1) as f32;

                if self.gesture == GestureMode::Pressed {
                    if self.about_open {
                        if dx.abs() > slop || dy.abs() > slop {
                            if self.hit_test(x, y).map(|hb| hb.id) != self.pressed_control {
                                self.pressed_control = None;
                            }
                        }
                    } else if dx.abs() > slop && dx.abs() > dy.abs() * 1.15 {
                        // Decide between horizontal slider drag vs vertical body scroll
                        if let Some(hb) = self.hit_test(self.down_x, self.down_y) {
                            if is_slider(hb.id) {
                                self.gesture = GestureMode::DraggingSlider(hb.id, hb.stops);
                                self.pressed_control = Some(hb.id);
                            }
                        }
                    } else if dy.abs() > slop && self.down_y >= self.body_top && self.down_y <= self.body_bottom {
                        self.gesture = GestureMode::Scrolling;
                        self.pressed_control = None;
                    }
                }

                match self.gesture {
                    GestureMode::Scrolling => {
                        let overscrolling = (self.scroll_y < 0.0 && step_dy > 0.0)
                            || (self.scroll_y > self.max_scroll_y && step_dy < 0.0);
                        let factor = if overscrolling { 0.35 } else { 1.0 };
                        self.scroll_y -= step_dy * factor;
                        let inst_vel = (-step_dy * 1000.0) / dt_ms;
                        self.scroll_vel = self.scroll_vel * 0.5 + inst_vel * 0.5;
                    }
                    GestureMode::DraggingSlider(ctrl_id, _) => {
                        if let Some(hb) = self.hit_boxes.iter().find(|h| h.id == ctrl_id).copied() {
                            let val = hb.stop_for_x(x, self.settings.is_rtl);
                            if let Some(act) = self.apply_slider_or_segment(ctrl_id, val) {
                                actions.push(act);
                            }
                        }
                    }
                    _ => {}
                }

                self.last_y = y;
                self.last_event_ms = event_time_ms;
            }
            TOUCH_UP => {
                if self.gesture == GestureMode::Pressed {
                    if let Some(hb) = self.hit_test(x, y) {
                        if Some(hb.id) == self.pressed_control {
                            if let Some(act) = self.trigger_tap(hb, x) {
                                actions.push(act);
                            }
                        }
                    }
                }
                self.gesture = GestureMode::Idle;
                self.pressed_control = None;
            }
            TOUCH_CANCEL => {
                self.gesture = GestureMode::Idle;
                self.pressed_control = None;
            }
            _ => {}
        }

        actions
    }

    fn apply_slider_or_segment(&mut self, id: ControlId, val: i32) -> Option<UiAction> {
        match id {
            ControlId::ResolutionSlider => {
                if self.settings.resolution != val {
                    self.settings.resolution = val;
                    return Some(UiAction { id: UiActionId::SetResolution, arg: val });
                }
            }
            ControlId::FpsSlider => {
                if self.settings.fps != val {
                    self.settings.fps = val;
                    return Some(UiAction { id: UiActionId::SetFps, arg: val });
                }
            }
            ControlId::BitrateSlider => {
                if self.settings.bitrate != val {
                    self.settings.bitrate = val;
                    return Some(UiAction { id: UiActionId::SetBitrate, arg: val });
                }
            }
            ControlId::CodecSeg => {
                if self.settings.codec != val {
                    self.settings.codec = val;
                    return Some(UiAction { id: UiActionId::SetCodec, arg: val });
                }
            }
            ControlId::OrientationSeg => {
                if self.settings.orientation != val {
                    self.settings.orientation = val;
                    return Some(UiAction { id: UiActionId::SetOrientation, arg: val });
                }
            }
            ControlId::BitrateModeSeg => {
                if self.settings.bitrate_mode != val {
                    self.settings.bitrate_mode = val;
                    return Some(UiAction { id: UiActionId::SetBitrateMode, arg: val });
                }
            }
            ControlId::AudioSourceSeg => {
                if self.settings.audio_source != val {
                    self.settings.audio_source = val;
                    return Some(UiAction { id: UiActionId::SetAudioSource, arg: val });
                }
            }
            ControlId::AudioQualitySeg => {
                if self.settings.audio_quality != val {
                    self.settings.audio_quality = val;
                    return Some(UiAction { id: UiActionId::SetAudioQuality, arg: val });
                }
            }
            ControlId::AudioMixBalanceSeg => {
                if self.settings.audio_mix_balance != val {
                    self.settings.audio_mix_balance = val;
                    return Some(UiAction { id: UiActionId::SetAudioMixBalance, arg: val });
                }
            }
            ControlId::CaptureModeSeg => {
                if self.settings.capture_mode != val {
                    self.settings.capture_mode = val;
                    return Some(UiAction { id: UiActionId::SetCaptureMode, arg: val });
                }
            }
            ControlId::BubbleRecModeSeg => {
                if self.settings.bubble_rec_mode != val {
                    self.settings.bubble_rec_mode = val;
                    return Some(UiAction { id: UiActionId::SetBubbleRecMode, arg: val });
                }
            }
            ControlId::CountdownSeg => {
                if self.settings.countdown_mode != val {
                    self.settings.countdown_mode = val;
                    return Some(UiAction { id: UiActionId::SetCountdown, arg: val });
                }
            }
            _ => {}
        }
        None
    }

    fn trigger_tap(&mut self, hb: HitBox, x: f32) -> Option<UiAction> {
        match hb.id {
            ControlId::BtnRecordings => Some(UiAction { id: UiActionId::TapOpenRecordings, arg: 0 }),
            ControlId::BtnLang => Some(UiAction { id: UiActionId::TapLanguage, arg: 0 }),
            ControlId::BtnAbout => {
                self.about_open = true;
                None
            }
            ControlId::BtnGuide => Some(UiAction { id: UiActionId::TapGuide, arg: 0 }),
            ControlId::BtnSource => Some(UiAction { id: UiActionId::TapSource, arg: 0 }),
            ControlId::AboutBackdrop | ControlId::BtnAboutClose => {
                self.about_open = false;
                None
            }
            ControlId::AboutCard => None,
            ControlId::BtnAboutGithub => Some(UiAction { id: UiActionId::TapAboutGithub, arg: 0 }),
            ControlId::BtnAboutKofi => Some(UiAction { id: UiActionId::TapAboutKofi, arg: 0 }),
            ControlId::ThemeCard(idx) => {
                self.settings.theme = UiTheme::from_index(idx);
                Some(UiAction { id: UiActionId::SetTheme, arg: idx })
            }
            ControlId::AccentSwatch(idx) => {
                self.settings.accent_idx = idx;
                Some(UiAction { id: UiActionId::SetAccent, arg: idx })
            }
            ControlId::BtnSelectArea => Some(UiAction { id: UiActionId::TapSelectArea, arg: 0 }),
            ControlId::SwitchFloatingBubble => {
                let next = !self.settings.floating_bubble;
                self.settings.floating_bubble = next;
                Some(UiAction { id: UiActionId::SetFloatingBubble, arg: if next { 1 } else { 0 } })
            }
            ControlId::SwitchBubbleGear => {
                let next = !self.settings.bubble_gear;
                self.settings.bubble_gear = next;
                Some(UiAction { id: UiActionId::SetBubbleGear, arg: if next { 1 } else { 0 } })
            }
            ControlId::SwitchShowTouches => {
                let next = !self.settings.show_touches;
                self.settings.show_touches = next;
                Some(UiAction { id: UiActionId::SetShowTouches, arg: if next { 1 } else { 0 } })
            }
            ControlId::SwitchStatsOverlay => {
                let next = !self.settings.stats_overlay;
                self.settings.stats_overlay = next;
                Some(UiAction { id: UiActionId::SetStatsOverlay, arg: if next { 1 } else { 0 } })
            }
            ControlId::SwitchHdrVideo => {
                let next = !self.settings.hdr_enabled;
                self.settings.hdr_enabled = next;
                Some(UiAction { id: UiActionId::SetHdrEnabled, arg: if next { 1 } else { 0 } })
            }
            ControlId::SwitchStopScreenOff => {
                let next = !self.settings.stop_on_screen_off;
                self.settings.stop_on_screen_off = next;
                Some(UiAction { id: UiActionId::SetStopOnScreenOff, arg: if next { 1 } else { 0 } })
            }
            ControlId::RowEditNaming => Some(UiAction { id: UiActionId::TapEditNamingTemplate, arg: 0 }),
            ControlId::BtnChangeSave => Some(UiAction { id: UiActionId::TapChangeSaveLocation, arg: 0 }),
            ControlId::BtnResetSave => Some(UiAction { id: UiActionId::TapResetSaveLocation, arg: 0 }),
            ControlId::BtnShizuku => Some(UiAction { id: UiActionId::TapShizukuAction, arg: 0 }),
            ControlId::BtnCustomizeFacecam => Some(UiAction { id: UiActionId::TapFacecamCustomize, arg: 0 }),
            ControlId::BtnRecordStop => Some(UiAction { id: UiActionId::TapRecordStop, arg: 0 }),
            ControlId::BtnUpdate => Some(UiAction { id: UiActionId::TapUpdate, arg: 0 }),
            ControlId::BtnUpdateClose => Some(UiAction { id: UiActionId::DismissUpdate, arg: 0 }),

            // Sliders map linearly by stop center
            ControlId::ResolutionSlider | ControlId::FpsSlider | ControlId::BitrateSlider => {
                let val = hb.stop_for_x(x, self.settings.is_rtl);
                self.apply_slider_or_segment(hb.id, val)
            }

            // Segmented controls divide width into equal buckets
            ControlId::CodecSeg
            | ControlId::OrientationSeg
            | ControlId::BitrateModeSeg
            | ControlId::AudioSourceSeg
            | ControlId::AudioQualitySeg
            | ControlId::AudioMixBalanceSeg
            | ControlId::CaptureModeSeg
            | ControlId::BubbleRecModeSeg
            | ControlId::CountdownSeg => {
                let val = hb.segment_for_x(x, self.settings.is_rtl);
                self.apply_slider_or_segment(hb.id, val)
            }
        }
    }

    /// Exports visible interactive controls as flat `[a11y_id, left, top, right, bottom]` tuples
    /// for Android TalkBack `ExploreByTouchHelper`.
    pub fn visible_a11y_nodes(&self) -> Vec<i32> {
        let mut out = Vec::with_capacity(self.hit_boxes.len() * 5);
        for hb in &self.hit_boxes {
            if self.about_open {
                if !matches!(
                    hb.id,
                    ControlId::BtnAboutGithub | ControlId::BtnAboutKofi | ControlId::BtnAboutClose
                ) {
                    continue;
                }
            } else if is_modal_control(hb.id) {
                continue;
            }
            let (top, bottom) = if hb.pinned {
                (hb.y.max(0.0), (hb.y + hb.h).min(self.height))
            } else {
                (hb.y.max(self.body_top), (hb.y + hb.h).min(self.body_bottom))
            };
            if bottom - top < 4.0 || hb.w < 4.0 {
                continue;
            }
            out.push(hb.id.a11y_id());
            out.push(hb.x.round() as i32);
            out.push(top.round() as i32);
            out.push((hb.x + hb.w).round() as i32);
            out.push(bottom.round() as i32);
        }
        out
    }

    /// Activates an interactive control via TalkBack double-tap (toggles switches, triggers buttons,
    /// or cycles segmented/slider options to the next stop).
    pub fn activate_a11y_node(&mut self, a11y_id: i32) -> Option<UiAction> {
        let hb = self
            .hit_boxes
            .iter()
            .find(|h| h.id.a11y_id() == a11y_id)
            .copied()?;
        if hb.stops > 1 {
            let cur = match hb.id {
                ControlId::ResolutionSlider => self.settings.resolution,
                ControlId::FpsSlider => self.settings.fps,
                ControlId::BitrateSlider => self.settings.bitrate,
                ControlId::CodecSeg => self.settings.codec,
                ControlId::OrientationSeg => self.settings.orientation,
                ControlId::BitrateModeSeg => self.settings.bitrate_mode,
                ControlId::AudioSourceSeg => self.settings.audio_source,
                ControlId::AudioQualitySeg => self.settings.audio_quality,
                ControlId::AudioMixBalanceSeg => self.settings.audio_mix_balance,
                ControlId::CaptureModeSeg => self.settings.capture_mode,
                ControlId::BubbleRecModeSeg => self.settings.bubble_rec_mode,
                ControlId::CountdownSeg => self.settings.countdown_mode,
                _ => 0,
            };
            let next = (cur + 1) % hb.stops;
            self.apply_slider_or_segment(hb.id, next)
        } else {
            self.trigger_tap(hb, hb.x + hb.w * 0.5)
        }
    }
}

impl Default for UiEngine {
    fn default() -> Self {
        Self::new()
    }
}

#[inline]
fn is_modal_control(id: ControlId) -> bool {
    matches!(
        id,
        ControlId::AboutBackdrop
            | ControlId::AboutCard
            | ControlId::BtnAboutGithub
            | ControlId::BtnAboutKofi
            | ControlId::BtnAboutClose
    )
}

#[inline]
fn is_slider(id: ControlId) -> bool {
    matches!(
        id,
        ControlId::ResolutionSlider
            | ControlId::FpsSlider
            | ControlId::BitrateSlider
            | ControlId::CodecSeg
            | ControlId::OrientationSeg
            | ControlId::BitrateModeSeg
            | ControlId::AudioSourceSeg
            | ControlId::AudioQualitySeg
            | ControlId::AudioMixBalanceSeg
            | ControlId::CaptureModeSeg
            | ControlId::BubbleRecModeSeg
            | ControlId::CountdownSeg
    )
}
