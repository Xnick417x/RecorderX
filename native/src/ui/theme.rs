//! Live-switchable visual themes and accent palette for RecorderX's Rust UI.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum UiTheme {
    Amoled = 0,
    Frost = 1,
    Slate = 2,
}

impl UiTheme {
    pub fn from_index(idx: i32) -> Self {
        match idx {
            1 => Self::Frost,
            2 => Self::Slate,
            _ => Self::Amoled,
        }
    }
}

/// 12-color accent palette matching `GlassStyleHelper.ACCENT_COLORS` (ARGB 0xAARRGGBB).
pub const ACCENT_PALETTE: [u32; 12] = [
    0xFFFB_BF24, // 0: Amber Yellow
    0xFF95_75CD, // 1: Lavender Purple
    0xFF10_B981, // 2: Emerald Green
    0xFFEF_4444, // 3: Sunset Red
    0xFF3B_82F6, // 4: Ocean Blue
    0xFFEC_4899, // 5: Sakura Pink
    0xFF06_B6D4, // 6: Cyan/Teal
    0xFF7C_3AED, // 7: Deep Violet
    0xFF84_CC16, // 8: Lime Green
    0xFFF9_7316, // 9: Vibrant Orange
    0xFF63_66F1, // 10: Indigo
    0xFFF4_3F5E, // 11: Rose Pink
];

#[inline]
pub fn accent_color(index: i32) -> u32 {
    if (0..ACCENT_PALETTE.len() as i32).contains(&index) {
        ACCENT_PALETTE[index as usize]
    } else {
        ACCENT_PALETTE[6] // Cyan fallback
    }
}

#[inline]
pub const fn with_alpha(argb: u32, alpha: u8) -> u32 {
    ((alpha as u32) << 24) | (argb & 0x00FF_FFFF)
}

#[inline]
pub fn blend(base: u32, overlay: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let inv = 1.0 - t;
    let a = (((base >> 24) & 0xFF) as f32 * inv + ((overlay >> 24) & 0xFF) as f32 * t).round() as u32;
    let r = (((base >> 16) & 0xFF) as f32 * inv + ((overlay >> 16) & 0xFF) as f32 * t).round() as u32;
    let g = (((base >> 8) & 0xFF) as f32 * inv + ((overlay >> 8) & 0xFF) as f32 * t).round() as u32;
    let b = ((base & 0xFF) as f32 * inv + (overlay & 0xFF) as f32 * t).round() as u32;
    (a.min(255) << 24) | (r.min(255) << 16) | (g.min(255) << 8) | b.min(255)
}

#[derive(Debug, Clone, Copy)]
pub struct ThemePalette {
    pub bg_top: u32,
    pub bg_bottom: u32,
    pub header_bg: u32,
    pub dock_bg: u32,
    pub card_top: u32,
    pub card_bottom: u32,
    pub card_stroke: u32,
    pub pill_bg: u32,
    pub pill_stroke: u32,
    pub track_bg: u32,
    pub text_primary: u32,
    pub text_secondary: u32,
    pub text_muted: u32,
    pub accent: u32,
    pub accent_soft: u32,
    pub accent_on: u32,
    pub danger: u32,
    pub card_radius_dp: f32,
    pub pill_radius_dp: f32,
}

impl ThemePalette {
    pub fn build(theme: UiTheme, accent_idx: i32) -> Self {
        let accent = accent_color(accent_idx);
        match theme {
            UiTheme::Amoled => Self {
                bg_top: 0xFF00_0000,
                bg_bottom: 0xFF00_0000,
                header_bg: 0xFA00_0000,
                dock_bg: 0xFA00_0000,
                card_top: 0xFF00_0000,
                card_bottom: 0xFF00_0000,
                card_stroke: with_alpha(blend(0xFF22_262E, accent, 0.25), 0xB8),
                pill_bg: 0xFF07_080A,
                pill_stroke: with_alpha(accent, 0x8C),
                track_bg: 0xFF10_1216,
                text_primary: 0xFFF8_FAFC,
                text_secondary: 0xFFB0_BAC8,
                text_muted: 0xFF6B_7688,
                accent,
                accent_soft: with_alpha(accent, 0x26),
                accent_on: 0xFF04_090D,
                danger: 0xFFEF_4444,
                card_radius_dp: 14.0,
                pill_radius_dp: 10.0,
            },
            UiTheme::Frost => {
                let bg_top = blend(0xFF05_0A14, accent, 0.20);
                let bg_bottom = blend(0xFF08_0C18, accent, 0.05);
                Self {
                    bg_top,
                    bg_bottom,
                    header_bg: with_alpha(blend(0xFF06_0B16, accent, 0.16), 0xD8),
                    dock_bg: with_alpha(blend(0xFF06_0B16, accent, 0.12), 0xDE),
                    card_top: with_alpha(blend(0xFF14_1E30, accent, 0.28), 0x7A),
                    card_bottom: with_alpha(blend(0xFF07_0B14, accent, 0.12), 0x9E),
                    card_stroke: with_alpha(blend(0xFFB8_D4FF, accent, 0.45), 0x48),
                    pill_bg: with_alpha(blend(0xFF0B_1220, accent, 0.22), 0x88),
                    pill_stroke: with_alpha(blend(0xFFCC_E0FF, accent, 0.55), 0x58),
                    track_bg: with_alpha(blend(0xFF05_0810, accent, 0.12), 0x8A),
                    text_primary: 0xFFFF_FFFF,
                    text_secondary: 0xFFD9_E4F5,
                    text_muted: 0xFF9C_B0CE,
                    accent,
                    accent_soft: with_alpha(accent, 0x42),
                    accent_on: 0xFF04_090D,
                    danger: 0xFFF4_3F5E,
                    card_radius_dp: 20.0,
                    pill_radius_dp: 13.0,
                }
            }
            UiTheme::Slate => {
                let bg = blend(0xFF0D_1117, accent, 0.07);
                let card = blend(0xFF16_1D27, accent, 0.12);
                let pill = blend(0xFF1E_2734, accent, 0.16);
                let track = blend(0xFF24_2E3D, accent, 0.14);
                let stroke = with_alpha(blend(0xFF3A_485E, accent, 0.42), 0xD8);
                Self {
                    bg_top: bg,
                    bg_bottom: bg,
                    header_bg: with_alpha(bg, 0xF4),
                    dock_bg: with_alpha(bg, 0xF6),
                    card_top: card,
                    card_bottom: card,
                    card_stroke: stroke,
                    pill_bg: pill,
                    pill_stroke: with_alpha(accent, 0x99),
                    track_bg: track,
                    text_primary: 0xFFF3_F6FA,
                    text_secondary: 0xFFBE_CAE0,
                    text_muted: 0xFF82_93AE,
                    accent,
                    accent_soft: with_alpha(accent, 0x30),
                    accent_on: 0xFF05_0A10,
                    danger: 0xFFEF_4444,
                    card_radius_dp: 16.0,
                    pill_radius_dp: 12.0,
                }
            }
        }
    }
}
