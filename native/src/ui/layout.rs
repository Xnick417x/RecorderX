//! Pure-Rust responsive layout & 2D draw-command generator for RecorderX's custom UI.
//!
//! Emits both the binary `DrawList` and exact `HitBox` array in a single pass so
//! visual geometry and touch targets can never drift out of sync.

use crate::ui::commands::{
    StrId, ALIGN_CENTER, ALIGN_LEFT, ALIGN_RIGHT, WEIGHT_BOLD, WEIGHT_MONO_BOLD, WEIGHT_REGULAR,
};
use crate::ui::state::{ControlId, HitBox, UiEngine};
use crate::ui::theme::{blend, with_alpha, ThemePalette, UiTheme, ACCENT_PALETTE};

impl UiEngine {
    /// Performs full layout + command encoding for the current frame.
    pub fn layout_and_draw(&mut self) {
        self.hit_boxes.clear();
        self.draw_list.clear();

        let pal = ThemePalette::build(self.settings.theme, self.settings.accent_idx);
        let w = self.width;
        let h = self.height;
        let pad = self.dp(16.0);
        let content_w = (w - pad * 2.0).max(self.dp(240.0));

        // 1. Background gradient fill
        self.draw_list.gradient_round_rect(
            0.0,
            0.0,
            w,
            h,
            0.0,
            pal.bg_top,
            pal.bg_bottom,
            0,
            0.0,
        );

        // Luminous parallax ambient orbs behind smoked glass cards in Frost theme
        if self.settings.theme == UiTheme::Frost {
            let parallax = self.scroll_y * 0.18;
            let orb_a = with_alpha(pal.accent, 0x64);
            let orb_b = with_alpha(blend(pal.accent, 0xFF7C_3AED, 0.42), 0x52);
            let orb_c = with_alpha(pal.accent, 0x3C);
            let clear_accent = with_alpha(pal.accent, 0x00);

            self.draw_list.radial_glow(
                w * 0.14,
                h * 0.18 - parallax * 0.6,
                w * 0.68,
                orb_a,
                clear_accent,
            );
            self.draw_list.radial_glow(
                w * 0.88,
                h * 0.46 - parallax,
                w * 0.72,
                orb_b,
                with_alpha(orb_b, 0x00),
            );
            self.draw_list.radial_glow(
                w * 0.22,
                h * 0.84 - parallax * 0.4,
                w * 0.62,
                orb_c,
                clear_accent,
            );
        }

        // Compute pinned header & bottom dock geometry
        let header_h = self.top_inset + self.dp(108.0);
        let dock_h = self.bottom_inset + self.dp(82.0) + self.update_banner_space();
        self.body_top = header_h;
        self.body_bottom = (h - dock_h).max(header_h + self.dp(100.0));

        // 2. Scrollable cards clipped cleanly between header and bottom dock
        self.draw_list
            .clip_rect(0.0, self.body_top, w, self.body_bottom - self.body_top);

        let start_y = self.body_top + self.dp(12.0) - self.scroll_y;
        let mut y = start_y;

        y = self.draw_capture_card(pad, y, content_w, &pal);
        y += self.dp(14.0);

        y = self.draw_video_card(pad, y, content_w, &pal);
        y += self.dp(14.0);

        y = self.draw_audio_card(pad, y, content_w, &pal);
        y += self.dp(14.0);

        y = self.draw_tools_card(pad, y, content_w, &pal);
        y += self.dp(14.0);

        y = self.draw_storage_card(pad, y, content_w, &pal);
        y += self.dp(14.0);

        y = self.draw_appearance_card(pad, y, content_w, &pal);
        y += self.dp(22.0);

        let total_content_h = (y - start_y).max(0.0);
        let viewport_body_h = (self.body_bottom - self.body_top).max(1.0);
        self.max_scroll_y = (total_content_h - viewport_body_h + self.dp(12.0)).max(0.0);

        self.draw_list.restore_clip();

        // 3. Pinned Top Header (drawn over scrolled content)
        self.draw_header(pad, content_w, header_h, &pal);

        // 4. Pinned Bottom Action Dock (START / STOP RECORDING)
        self.draw_bottom_dock(pad, content_w, dock_h, &pal);
        self.draw_update_banner(h - dock_h, &pal);

        // 5. Optional Theme-Coordinated About Modal Overlay
        if self.about_open {
            self.draw_about_modal(content_w, &pal);
        }

        // 6. Mirror geometry and hit-boxes cleanly when running under an RTL locale
        if self.settings.is_rtl {
            self.draw_list.mirror_horizontal(w);
            for hb in &mut self.hit_boxes {
                hb.x = w - (hb.x + hb.w);
            }
        }
    }

    fn draw_header(&mut self, pad: f32, content_w: f32, header_h: f32, pal: &ThemePalette) {
        self.draw_list
            .round_rect(0.0, 0.0, self.width, header_h, 0.0, pal.header_bg, 0, 0.0);
        self.draw_list.line(
            0.0,
            header_h - self.dp(1.0),
            self.width,
            header_h - self.dp(1.0),
            pal.card_stroke,
            self.dp(1.0),
        );

        let top_row_y = self.top_inset + self.dp(12.0);

        // Compact top-right utility pills: [ABOUT] [LANG] [GUIDE] [LAST]
        let pill_h = self.dp(30.0);
        let pill_y = top_row_y + self.dp(5.0);
        let gap = self.dp(4.0);
        let right_edge = pad + content_w;

        let rec_w = self.dp(44.0);
        let rec_x = right_edge - rec_w;
        self.draw_header_pill(
            rec_x,
            pill_y,
            rec_w,
            pill_h,
            StrId::BtnRecordings,
            ControlId::BtnRecordings,
            pal,
        );

        let guide_w = self.dp(46.0);
        let guide_x = rec_x - gap - guide_w;
        self.draw_header_pill(
            guide_x,
            pill_y,
            guide_w,
            pill_h,
            StrId::BtnGuide,
            ControlId::BtnGuide,
            pal,
        );

        let lang_w = self.dp(42.0);
        let lang_x = guide_x - gap - lang_w;
        self.draw_header_pill(
            lang_x,
            pill_y,
            lang_w,
            pill_h,
            StrId::BtnLang,
            ControlId::BtnLang,
            pal,
        );

        let about_w = self.dp(46.0);
        let about_x = lang_x - gap - about_w;
        self.draw_header_pill(
            about_x,
            pill_y,
            about_w,
            pill_h,
            StrId::BtnAbout,
            ControlId::BtnAbout,
            pal,
        );

        // Compact brand title ("Screen RecorderX") + Rust NDK badge sized cleanly up to ABOUT pill
        let title_max_w = (about_x - pad - self.dp(6.0)).max(self.dp(116.0));
        self.draw_list.text(
            pad,
            top_row_y + self.dp(19.0),
            title_max_w,
            self.dp(15.0),
            pal.accent,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            StrId::AppTitle,
        );
        self.draw_list.text(
            pad,
            top_row_y + self.dp(35.0),
            title_max_w,
            self.dp(9.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_MONO_BOLD,
            StrId::EngineBadge,
        );

        // Live Spec Telemetry Pill (full width below title row)
        let spec_y = self.top_inset + self.dp(60.0);
        let spec_h = self.dp(36.0);
        self.draw_list.round_rect(
            pad,
            spec_y,
            content_w,
            spec_h,
            self.dp(pal.pill_radius_dp),
            pal.pill_bg,
            pal.pill_stroke,
            self.dp(1.2),
        );
        self.draw_list.text(
            pad + content_w * 0.5,
            spec_y + spec_h * 0.64,
            content_w - self.dp(16.0),
            self.dp(12.0),
            pal.text_primary,
            ALIGN_CENTER,
            WEIGHT_MONO_BOLD,
            StrId::LiveSpec,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_header_pill(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        label: StrId,
        id: ControlId,
        pal: &ThemePalette,
    ) {
        let pressed = self.pressed_control == Some(id);
        self.draw_list.round_rect(
            x,
            y,
            w,
            h,
            self.dp(8.5),
            if pressed { pal.accent_soft } else { pal.pill_bg },
            pal.pill_stroke,
            self.dp(1.1),
        );
        self.draw_list.text(
            x + w * 0.5,
            y + h * 0.64,
            w - self.dp(4.0),
            self.dp(9.5),
            pal.text_primary,
            ALIGN_CENTER,
            WEIGHT_BOLD,
            label,
        );
        self.hit_boxes.push(HitBox {
            x,
            y,
            w,
            h,
            id,
            stops: 0,
            pinned: true,
        });
    }

    fn draw_about_modal(&mut self, content_w: f32, pal: &ThemePalette) {
        let w = self.width;
        let h = self.height;

        // Dimmed backdrop scrim (tapping outside the card dismisses the popup)
        self.draw_list
            .round_rect(0.0, 0.0, w, h, 0.0, 0xCC00_0000, 0, 0.0);
        self.hit_boxes.push(HitBox {
            x: 0.0,
            y: 0.0,
            w,
            h,
            id: ControlId::AboutBackdrop,
            stops: 0,
            pinned: true,
        });

        let card_w = content_w.min(self.dp(348.0));
        let inner_w = card_w - self.dp(32.0);
        let inner_w_dp = inner_w / self.density;
        let chars_per_line = (inner_w_dp / 5.4).max(34.0) * 0.86;
        let est_line_h = self.dp(18.0);
        let body_h = if self.about_body_h > 1.0 {
            self.about_body_h
        } else {
            (385.0 / chars_per_line).ceil().clamp(6.0, 12.0) * est_line_h
        };
        let thanks_h = if self.about_thanks_h > 1.0 {
            self.about_thanks_h
        } else {
            (180.0 / chars_per_line).ceil().clamp(3.0, 6.0) * est_line_h
        };
        let card_h = self.dp(207.0) + body_h + thanks_h;
        let card_x = (w - card_w) * 0.5;
        let card_y = (h - card_h) * 0.5;
        let radius = self.dp(pal.card_radius_dp);

        let (card_top, card_bot, card_stroke) = match self.settings.theme {
            UiTheme::Amoled => (0xFF06_070A, 0xFF02_0304, pal.pill_stroke),
            UiTheme::Frost => (
                with_alpha(blend(0xFF14_1E30, pal.accent, 0.28), 0xEC),
                with_alpha(blend(0xFF07_0B14, pal.accent, 0.14), 0xF5),
                pal.pill_stroke,
            ),
            UiTheme::Slate => (
                pal.card_top,
                blend(pal.card_bottom, 0xFF00_0000, 0.10),
                pal.pill_stroke,
            ),
        };

        if self.settings.theme == UiTheme::Frost {
            self.draw_list.radial_glow(
                card_x + card_w * 0.82,
                card_y + card_h * 0.22,
                card_w * 0.65,
                with_alpha(pal.accent, 0x38),
                with_alpha(pal.accent, 0x00),
            );
        }

        self.draw_list.gradient_round_rect(
            card_x,
            card_y,
            card_w,
            card_h,
            radius,
            card_top,
            card_bot,
            card_stroke,
            self.dp(1.3),
        );

        if self.settings.theme == UiTheme::Frost {
            self.draw_list.gradient_round_rect(
                card_x + self.dp(1.5),
                card_y + self.dp(1.5),
                card_w - self.dp(3.0),
                self.dp(18.0),
                (radius - self.dp(1.5)).max(self.dp(4.0)),
                0x1AFF_FFFF,
                0x00FF_FFFF,
                0,
                0.0,
            );
            self.draw_list.line(
                card_x + radius * 0.75,
                card_y + self.dp(1.3),
                card_x + card_w - radius * 0.75,
                card_y + self.dp(1.3),
                0x44FF_FFFF,
                self.dp(1.0),
            );
        }

        // Card hit-box absorbs taps on non-button areas so the modal stays open
        self.hit_boxes.push(HitBox {
            x: card_x,
            y: card_y,
            w: card_w,
            h: card_h,
            id: ControlId::AboutCard,
            stops: 0,
            pinned: true,
        });

        let inner_x = card_x + self.dp(16.0);
        let mut cy = card_y + self.dp(16.0);

        // Top row: ABOUT label (left) + Version tag + subtle close X button (right)
        let close_sz = self.dp(24.0);
        let close_x = inner_x + inner_w - close_sz;
        let close_y = cy - self.dp(4.0);
        let close_pressed = self.pressed_control == Some(ControlId::BtnAboutClose);
        self.draw_list.text(
            inner_x,
            cy + self.dp(10.0),
            inner_w * 0.5,
            self.dp(11.0),
            pal.accent,
            ALIGN_LEFT,
            WEIGHT_MONO_BOLD,
            StrId::AboutTitle,
        );
        self.draw_list.text(
            close_x - self.dp(8.0),
            cy + self.dp(10.0),
            inner_w * 0.35,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_RIGHT,
            WEIGHT_MONO_BOLD,
            StrId::AboutVersion,
        );
        self.draw_list.round_rect(
            close_x,
            close_y,
            close_sz,
            close_sz,
            close_sz * 0.5,
            if close_pressed { pal.accent_soft } else { pal.pill_bg },
            pal.card_stroke,
            self.dp(1.0),
        );
        let cx_mid = close_x + close_sz * 0.5;
        let cy_mid = close_y + close_sz * 0.5;
        let x_arm = self.dp(4.2);
        let x_col = if close_pressed { pal.accent } else { pal.text_secondary };
        self.draw_list.line(cx_mid - x_arm, cy_mid - x_arm, cx_mid + x_arm, cy_mid + x_arm, x_col, self.dp(1.6));
        self.draw_list.line(cx_mid + x_arm, cy_mid - x_arm, cx_mid - x_arm, cy_mid + x_arm, x_col, self.dp(1.6));
        self.hit_boxes.push(HitBox {
            x: close_x - self.dp(6.0),
            y: close_y - self.dp(6.0),
            w: close_sz + self.dp(12.0),
            h: close_sz + self.dp(12.0),
            id: ControlId::BtnAboutClose,
            stops: 0,
            pinned: true,
        });

        // App Title
        cy += self.dp(22.0);
        self.draw_list.text(
            inner_x,
            cy + self.dp(13.0),
            inner_w,
            self.dp(17.0),
            pal.text_primary,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            StrId::AppTitle,
        );

        // Word-wrapped About description
        cy += self.dp(24.0);
        self.draw_list.text_wrap(
            inner_x,
            cy,
            inner_w,
            self.dp(11.5),
            pal.text_secondary,
            ALIGN_LEFT,
            WEIGHT_REGULAR,
            StrId::AboutBody,
        );

        // Word-wrapped thank-you & Ko-fi support message (clean 14dp paragraph gap)
        cy += body_h + self.dp(14.0);
        self.draw_list.text_wrap(
            inner_x,
            cy,
            inner_w,
            self.dp(11.5),
            blend(pal.text_primary, pal.accent, 0.25),
            ALIGN_LEFT,
            WEIGHT_REGULAR,
            StrId::AboutThanks,
        );

        // Subtle divider (clean 16dp gap below second paragraph)
        cy += thanks_h + self.dp(16.0);
        self.draw_list.line(
            inner_x,
            cy,
            inner_x + inner_w,
            cy,
            pal.card_stroke,
            self.dp(1.0),
        );

        // Stacked full-width GitHub + Ko-fi footer pills (no unused 3rd footer pill)
        cy += self.dp(14.0);
        let btn_h = self.dp(38.0);
        let btn_gap = self.dp(9.0);
        let btn_r = self.dp(pal.pill_radius_dp.min(11.0));

        let gh_pressed = self.pressed_control == Some(ControlId::BtnAboutGithub);
        self.draw_list.round_rect(
            inner_x,
            cy,
            inner_w,
            btn_h,
            btn_r,
            if gh_pressed { pal.accent_soft } else { pal.pill_bg },
            pal.pill_stroke,
            self.dp(1.2),
        );
        self.draw_list.text(
            inner_x + inner_w * 0.5,
            cy + btn_h * 0.63,
            inner_w - self.dp(12.0),
            self.dp(12.0),
            pal.text_primary,
            ALIGN_CENTER,
            WEIGHT_BOLD,
            StrId::AboutBtnGithub,
        );
        self.hit_boxes.push(HitBox {
            x: inner_x,
            y: cy,
            w: inner_w,
            h: btn_h,
            id: ControlId::BtnAboutGithub,
            stops: 0,
            pinned: true,
        });

        cy += btn_h + btn_gap;
        let kofi_pressed = self.pressed_control == Some(ControlId::BtnAboutKofi);
        let kofi_top = blend(pal.accent, 0xFFFF_FFFF, if kofi_pressed { 0.16 } else { 0.04 });
        let kofi_bot = blend(pal.accent, 0xFF00_0000, 0.14);
        self.draw_list.gradient_round_rect(
            inner_x,
            cy,
            inner_w,
            btn_h,
            btn_r,
            kofi_top,
            kofi_bot,
            with_alpha(0xFFFF_FFFF, 0x24),
            self.dp(1.0),
        );
        self.draw_list.text(
            inner_x + inner_w * 0.5,
            cy + btn_h * 0.63,
            inner_w - self.dp(12.0),
            self.dp(12.0),
            pal.accent_on,
            ALIGN_CENTER,
            WEIGHT_BOLD,
            StrId::AboutBtnKofi,
        );
        self.hit_boxes.push(HitBox {
            x: inner_x,
            y: cy,
            w: inner_w,
            h: btn_h,
            id: ControlId::BtnAboutKofi,
            stops: 0,
            pinned: true,
        });
    }

    fn draw_bottom_dock(&mut self, pad: f32, content_w: f32, dock_h: f32, pal: &ThemePalette) {
        let dock_y = self.height - dock_h;
        self.draw_list
            .round_rect(0.0, dock_y, self.width, dock_h, 0.0, pal.dock_bg, 0, 0.0);
        self.draw_list.line(
            0.0,
            dock_y,
            self.width,
            dock_y,
            pal.card_stroke,
            self.dp(1.0),
        );

        let btn_y = dock_y + self.update_banner_space() + self.dp(12.0);
        let btn_h = self.dp(56.0);
        let pressed = self.pressed_control == Some(ControlId::BtnRecordStop);

        let (fill_top, fill_bot, txt_color, label) = if self.settings.is_recording {
            let pulse = (self.pulse_phase.sin() * 0.5 + 0.5) * 0.22;
            let base = blend(pal.danger, 0xFFFF_FFFF, if pressed { 0.18 } else { pulse });
            let bot = blend(pal.danger, 0xFF00_0000, 0.22);
            (base, bot, 0xFFFF_FFFF, StrId::BtnStopRecording)
        } else {
            let top = blend(pal.accent, 0xFFFF_FFFF, if pressed { 0.16 } else { 0.05 });
            let bot = blend(pal.accent, 0xFF00_0000, 0.14);
            (top, bot, pal.accent_on, StrId::BtnStartRecording)
        };

        // Subtle outer glow ring while recording
        if self.settings.is_recording {
            let glow_alpha = ((self.pulse_phase.sin() * 0.5 + 0.5) * 90.0 + 35.0) as u8;
            self.draw_list.round_rect(
                pad - self.dp(3.0),
                btn_y - self.dp(3.0),
                content_w + self.dp(6.0),
                btn_h + self.dp(6.0),
                self.dp(18.0),
                0,
                with_alpha(pal.danger, glow_alpha),
                self.dp(2.5),
            );
        }

        self.draw_list.gradient_round_rect(
            pad,
            btn_y,
            content_w,
            btn_h,
            self.dp(15.0),
            fill_top,
            fill_bot,
            with_alpha(0xFFFF_FFFF, 0x2A),
            self.dp(1.0),
        );

        // Recording icon dot/square + label
        let cx = pad + content_w * 0.5;
        let cy = btn_y + btn_h * 0.62;
        if self.settings.is_recording {
            self.draw_list.text(
                cx,
                btn_y + btn_h * 0.45,
                content_w - self.dp(24.0),
                self.dp(15.0),
                txt_color,
                ALIGN_CENTER,
                WEIGHT_BOLD,
                label,
            );
            self.draw_list.text(
                cx,
                btn_y + btn_h * 0.80,
                content_w - self.dp(24.0),
                self.dp(12.0),
                with_alpha(txt_color, 0xE6),
                ALIGN_CENTER,
                WEIGHT_MONO_BOLD,
                StrId::LiveTimerText,
            );
        } else {
            self.draw_list.text(
                cx,
                cy,
                content_w - self.dp(24.0),
                self.dp(16.0),
                txt_color,
                ALIGN_CENTER,
                WEIGHT_BOLD,
                label,
            );
        }

        self.hit_boxes.push(HitBox {
            x: pad,
            y: btn_y,
            w: content_w,
            h: btn_h,
            id: ControlId::BtnRecordStop,
            stops: 0,
            pinned: true,
        });
    }

    fn begin_card(&mut self, x: f32, y: f32, w: f32, h: f32, title: StrId, pal: &ThemePalette) -> f32 {
        let radius = self.dp(pal.card_radius_dp);
        self.draw_list.gradient_round_rect(
            x,
            y,
            w,
            h,
            radius,
            pal.card_top,
            pal.card_bottom,
            pal.card_stroke,
            self.dp(1.2),
        );
        // Subtle top-edge glass sheen in Frost mode (crisp gleam without milky washout)
        if self.settings.theme == UiTheme::Frost {
            self.draw_list.gradient_round_rect(
                x + self.dp(1.5),
                y + self.dp(1.5),
                w - self.dp(3.0),
                self.dp(18.0),
                radius - self.dp(1.5),
                0x16FF_FFFF,
                0x00FF_FFFF,
                0,
                0.0,
            );
            self.draw_list.line(
                x + radius * 0.75,
                y + self.dp(1.2),
                x + w - radius * 0.75,
                y + self.dp(1.2),
                0x3CFF_FFFF,
                self.dp(1.0),
            );
        }
        self.draw_list.text(
            x + self.dp(16.0),
            y + self.dp(26.0),
            w - self.dp(32.0),
            self.dp(11.0),
            pal.accent,
            ALIGN_LEFT,
            WEIGHT_MONO_BOLD,
            title,
        );
        y + self.dp(40.0)
    }

    fn draw_appearance_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let card_h = self.dp(166.0);
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecAppearance, pal);

        let inner_x = x + self.dp(14.0);
        let inner_w = w - self.dp(28.0);
        let gap = self.dp(8.0);
        let card_w = (inner_w - gap * 2.0) / 3.0;
        let theme_h = self.dp(44.0);

        let slate_preview = blend(0xFF16_1D27, pal.accent, 0.14);
        let frost_preview = blend(0xFF1E_293B, pal.accent, 0.16);
        let themes = [
            (0, UiTheme::Amoled, StrId::ThemeAmoled, 0xFF00_0000),
            (1, UiTheme::Frost, StrId::ThemeFrost, frost_preview),
            (2, UiTheme::Slate, StrId::ThemeSlate, slate_preview),
        ];

        for (idx, theme_enum, str_id, preview_fill) in themes {
            let tx = inner_x + (idx as f32) * (card_w + gap);
            let active = self.settings.theme == theme_enum;
            self.draw_list.round_rect(
                tx,
                cy,
                card_w,
                theme_h,
                self.dp(12.0),
                if active { pal.accent_soft } else { preview_fill },
                if active { pal.accent } else { pal.card_stroke },
                self.dp(if active { 1.8 } else { 1.0 }),
            );
            self.draw_list.text(
                tx + card_w * 0.5,
                cy + theme_h * 0.62,
                card_w - self.dp(8.0),
                self.dp(12.0),
                if active { pal.accent } else { pal.text_secondary },
                ALIGN_CENTER,
                WEIGHT_BOLD,
                str_id,
            );
            self.hit_boxes.push(HitBox {
                x: tx,
                y: cy,
                w: card_w,
                h: theme_h,
                id: ControlId::ThemeCard(idx),
                stops: 0,
                pinned: false,
            });
        }

        cy += theme_h + self.dp(14.0);

        // Accent color swatches (12 circles in 1 clean responsive row)
        let swatch_step = inner_w / (ACCENT_PALETTE.len() as f32);
        let r = (swatch_step * 0.34).clamp(self.dp(8.5), self.dp(13.0));
        let swatch_cy = cy + self.dp(24.0);

        self.draw_list.text(
            inner_x,
            cy + self.dp(8.0),
            inner_w,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            StrId::LblAccent,
        );

        for (i, &col) in ACCENT_PALETTE.iter().enumerate() {
            let cx = inner_x + (i as f32 + 0.5) * swatch_step;
            let selected = self.settings.accent_idx == i as i32;
            if selected {
                self.draw_list.circle(cx, swatch_cy, r + self.dp(3.5), 0, 0xFFFF_FFFF, self.dp(2.0));
            }
            self.draw_list.circle(cx, swatch_cy, r, col, 0, 0.0);
            self.hit_boxes.push(HitBox {
                x: cx - swatch_step * 0.5,
                y: swatch_cy - self.dp(22.0),
                w: swatch_step,
                h: self.dp(44.0),
                id: ControlId::AccentSwatch(i as i32),
                stops: 0,
                pinned: false,
            });
        }

        y + card_h
    }

    fn draw_capture_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let show_crop = self.settings.capture_mode == 2;
        let card_h = self.dp(if show_crop { 388.0 } else { 330.0 });
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecCapture, pal);
        let ix = x + self.dp(14.0);
        let iw = w - self.dp(28.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblCaptureMode,
            &[StrId::ModeFull, StrId::ModeApp, StrId::ModeArea],
            self.settings.capture_mode,
            ControlId::CaptureModeSeg,
            pal,
        );

        if show_crop {
            cy += self.dp(10.0);
            cy = self.draw_action_row(
                ix,
                cy,
                iw,
                StrId::CropSummary,
                StrId::BtnSelectArea,
                ControlId::BtnSelectArea,
                pal,
            );
        }

        cy += self.dp(12.0);
        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblCountdown,
            &[StrId::CountdownOff, StrId::Countdown3s, StrId::Countdown5s],
            self.settings.countdown_mode,
            ControlId::CountdownSeg,
            pal,
        );

        cy += self.dp(8.0);
        cy = self.draw_switch_row(
            ix,
            cy,
            iw,
            StrId::LblFloatingBubble,
            self.settings.floating_bubble,
            ControlId::SwitchFloatingBubble,
            pal,
        );
        cy += self.dp(6.0);
        cy = self.draw_switch_row(
            ix,
            cy,
            iw,
            StrId::LblBubbleGear,
            self.settings.bubble_gear,
            ControlId::SwitchBubbleGear,
            pal,
        );
        cy += self.dp(6.0);
        let _ = self.draw_switch_row(
            ix,
            cy,
            iw,
            StrId::LblStopScreenOff,
            self.settings.stop_on_screen_off,
            ControlId::SwitchStopScreenOff,
            pal,
        );

        y + card_h
    }

    fn draw_video_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let show_hdr = self.settings.codec == 1 || self.settings.codec == 2;
        let card_h = self.dp(if show_hdr { 542.0 } else { 490.0 });
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecVideo, pal);
        let ix = x + self.dp(14.0);
        let iw = w - self.dp(28.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblCodec,
            &[StrId::CodecAvc, StrId::CodecHevc, StrId::CodecAv1, StrId::CodecAv1Sw],
            self.settings.codec,
            ControlId::CodecSeg,
            pal,
        );
        cy += self.dp(12.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblOrientation,
            &[StrId::OrientAuto, StrId::OrientPort, StrId::OrientLand],
            self.settings.orientation,
            ControlId::OrientationSeg,
            pal,
        );
        cy += self.dp(14.0);

        cy = self.draw_slider(
            ix,
            cy,
            iw,
            StrId::LblResolution,
            &[
                StrId::ResNative,
                StrId::Res4k,
                StrId::Res2k,
                StrId::ResFhd,
                StrId::ResHd,
                StrId::Res480,
            ],
            self.settings.resolution,
            ControlId::ResolutionSlider,
            pal,
        );
        cy += self.dp(14.0);

        cy = self.draw_slider(
            ix,
            cy,
            iw,
            StrId::LblFps,
            &[
                StrId::Fps24,
                StrId::Fps30,
                StrId::Fps60,
                StrId::Fps90,
                StrId::Fps120,
                StrId::FpsDyn,
            ],
            self.settings.fps,
            ControlId::FpsSlider,
            pal,
        );
        cy += self.dp(14.0);

        cy = self.draw_slider(
            ix,
            cy,
            iw,
            StrId::LblBitrate,
            &[
                StrId::Br4,
                StrId::Br8,
                StrId::Br12,
                StrId::Br18,
                StrId::Br24,
                StrId::Br32,
                StrId::BrDyn,
            ],
            self.settings.bitrate,
            ControlId::BitrateSlider,
            pal,
        );
        cy += self.dp(14.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblBitrateMode,
            &[StrId::ModeVbr, StrId::ModeCbr],
            self.settings.bitrate_mode,
            ControlId::BitrateModeSeg,
            pal,
        );
        if show_hdr {
            cy += self.dp(10.0);
            let _ = self.draw_switch_row(
                ix,
                cy,
                iw,
                StrId::LblHdrVideo,
                self.settings.hdr_enabled,
                ControlId::SwitchHdrVideo,
                pal,
            );
        }

        y + card_h
    }

    fn draw_audio_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let show_mix = self.settings.audio_source == 1 || self.settings.audio_source == 3;
        let card_h = self.dp(if show_mix { 268.0 } else { 194.0 });
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecAudio, pal);
        let ix = x + self.dp(14.0);
        let iw = w - self.dp(28.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblAudioSource,
            &[StrId::AudNone, StrId::AudMic, StrId::AudSys, StrId::AudSysMic],
            self.settings.audio_source,
            ControlId::AudioSourceSeg,
            pal,
        );
        cy += self.dp(14.0);

        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblAudioQuality,
            &[StrId::AqLow, StrId::AqHigh, StrId::AqExtreme],
            self.settings.audio_quality,
            ControlId::AudioQualitySeg,
            pal,
        );

        if show_mix {
            cy += self.dp(14.0);
            let _ = self.draw_segmented(
                ix,
                cy,
                iw,
                StrId::LblAudioMixBalance,
                &[StrId::MixGame, StrId::MixBalanced, StrId::MixVoice],
                self.settings.audio_mix_balance,
                ControlId::AudioMixBalanceSeg,
                pal,
            );
        }

        y + card_h
    }

    fn draw_storage_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let card_h = self.dp(192.0);
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecStorage, pal);
        let ix = x + self.dp(14.0);
        let iw = w - self.dp(28.0);

        self.draw_list.text(
            ix,
            cy + self.dp(10.0),
            iw,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            StrId::LblNaming,
        );
        cy += self.dp(16.0);
        cy = self.draw_action_row(
            ix,
            cy,
            iw,
            StrId::ValNaming,
            StrId::BtnEdit,
            ControlId::RowEditNaming,
            pal,
        );

        cy += self.dp(12.0);
        self.draw_list.text(
            ix,
            cy + self.dp(10.0),
            iw,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            StrId::LblSaveLocation,
        );
        cy += self.dp(16.0);

        // Save location row (optional RESET pill when SAF custom folder is active)
        let row_h = self.dp(46.0);
        self.draw_list.round_rect(
            ix,
            cy,
            iw,
            row_h,
            self.dp(12.0),
            pal.pill_bg,
            pal.card_stroke,
            self.dp(1.0),
        );
        let btn_w = self.dp(74.0);
        let btn_h = self.dp(32.0);
        let btn_y = cy + (row_h - btn_h) * 0.5;
        let change_x = ix + iw - btn_w - self.dp(8.0);

        let text_max_w = if self.settings.has_custom_save {
            let reset_w = self.dp(62.0);
            let reset_x = change_x - self.dp(6.0) - reset_w;
            self.draw_small_pill(
                reset_x,
                btn_y,
                reset_w,
                btn_h,
                StrId::BtnReset,
                ControlId::BtnResetSave,
                pal,
                false,
            );
            reset_x - ix - self.dp(18.0)
        } else {
            change_x - ix - self.dp(18.0)
        };

        self.draw_small_pill(
            change_x,
            btn_y,
            btn_w,
            btn_h,
            StrId::BtnChange,
            ControlId::BtnChangeSave,
            pal,
            false,
        );
        self.draw_list.text(
            ix + self.dp(12.0),
            cy + row_h * 0.62,
            text_max_w.max(self.dp(60.0)),
            self.dp(12.5),
            pal.text_primary,
            ALIGN_LEFT,
            WEIGHT_REGULAR,
            StrId::ValSaveLocation,
        );

        y + card_h
    }

    fn draw_tools_card(&mut self, x: f32, y: f32, w: f32, pal: &ThemePalette) -> f32 {
        let note_h = self.overlay_note_h.max(self.dp(14.0));
        let card_h = self.dp(384.0) + note_h;
        let mut cy = self.begin_card(x, y, w, card_h, StrId::SecTools, pal);
        let ix = x + self.dp(14.0);
        let iw = w - self.dp(28.0);

        cy = self.draw_labeled_action(
            ix,
            cy,
            iw,
            [StrId::LblFacecam, StrId::ValFacecamSummary, StrId::BtnCustomize],
            ControlId::BtnCustomizeFacecam,
            pal,
        );

        cy += self.dp(12.0);
        cy = self.draw_segmented(
            ix,
            cy,
            iw,
            StrId::LblBubbleRecMode,
            &[StrId::BubVis, StrId::BubHide, StrId::BubGhost],
            self.settings.bubble_rec_mode,
            ControlId::BubbleRecModeSeg,
            pal,
        );

        cy += self.dp(12.0);
        cy = self.draw_switch_row(
            ix,
            cy,
            iw,
            StrId::LblStatsOverlay,
            self.settings.stats_overlay,
            ControlId::SwitchStatsOverlay,
            pal,
        );

        cy += self.dp(2.0);
        self.draw_list.text_wrap(
            ix,
            cy,
            iw,
            self.dp(11.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_REGULAR,
            StrId::StatsOverlayNote,
        );

        cy += note_h + self.dp(14.0);
        self.draw_list.line(ix, cy, ix + iw, cy, pal.card_stroke, self.dp(1.0));

        cy += self.dp(14.0);
        cy = self.draw_labeled_action(
            ix,
            cy,
            iw,
            [StrId::LblShizuku, StrId::ValShizukuStatus, StrId::BtnShizukuAction],
            ControlId::BtnShizuku,
            pal,
        );

        cy += self.dp(10.0);
        let _ = self.draw_switch_row(
            ix,
            cy,
            iw,
            StrId::LblShowTouches,
            self.settings.show_touches,
            ControlId::SwitchShowTouches,
            pal,
        );

        y + card_h
    }

    fn draw_labeled_action(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        [label, summary, button]: [StrId; 3],
        id: ControlId,
        pal: &ThemePalette,
    ) -> f32 {
        self.draw_list.text(
            x,
            y + self.dp(10.0),
            w,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            label,
        );
        self.draw_action_row(x, y + self.dp(16.0), w, summary, button, id, pal)
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_small_pill(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        h: f32,
        label: StrId,
        id: ControlId,
        pal: &ThemePalette,
        pinned: bool,
    ) {
        let pressed = self.pressed_control == Some(id);
        self.draw_list.round_rect(
            x,
            y,
            w,
            h,
            self.dp(9.0),
            if pressed { pal.accent_soft } else { pal.pill_bg },
            pal.pill_stroke,
            self.dp(1.1),
        );
        self.draw_list.text(
            x + w * 0.5,
            y + h * 0.64,
            w - self.dp(8.0),
            self.dp(10.5),
            pal.text_primary,
            ALIGN_CENTER,
            WEIGHT_BOLD,
            label,
        );
        self.hit_boxes.push(HitBox {
            x,
            y,
            w,
            h,
            id,
            stops: 0,
            pinned,
        });
    }

    fn draw_action_row(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        summary: StrId,
        btn_label: StrId,
        id: ControlId,
        pal: &ThemePalette,
    ) -> f32 {
        let row_h = self.dp(46.0);
        self.draw_list.round_rect(
            x,
            y,
            w,
            row_h,
            self.dp(12.0),
            pal.pill_bg,
            pal.card_stroke,
            self.dp(1.0),
        );
        let btn_w = self.dp(92.0);
        let btn_h = self.dp(32.0);
        let btn_x = x + w - btn_w - self.dp(8.0);
        let btn_y = y + (row_h - btn_h) * 0.5;

        self.draw_list.text(
            x + self.dp(12.0),
            y + row_h * 0.62,
            (btn_x - x - self.dp(20.0)).max(self.dp(60.0)),
            self.dp(12.5),
            pal.text_primary,
            ALIGN_LEFT,
            WEIGHT_REGULAR,
            summary,
        );
        self.draw_small_pill(btn_x, btn_y, btn_w, btn_h, btn_label, id, pal, false);
        y + row_h
    }

    fn draw_switch_row(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        label: StrId,
        checked: bool,
        id: ControlId,
        pal: &ThemePalette,
    ) -> f32 {
        let row_h = self.dp(42.0);
        let sw_w = self.dp(48.0);
        let sw_h = self.dp(28.0);
        let sw_x = x + w - sw_w;
        let sw_y = y + (row_h - sw_h) * 0.5;

        self.draw_list.text(
            x,
            y + row_h * 0.62,
            (sw_x - x - self.dp(12.0)).max(self.dp(80.0)),
            self.dp(13.0),
            pal.text_primary,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            label,
        );

        let track_fill = if checked { pal.accent } else { pal.track_bg };
        let track_stroke = if checked { pal.accent } else { pal.card_stroke };
        self.draw_list.round_rect(
            sw_x,
            sw_y,
            sw_w,
            sw_h,
            sw_h * 0.5,
            track_fill,
            track_stroke,
            self.dp(1.0),
        );

        let thumb_r = sw_h * 0.38;
        let thumb_cx = if checked {
            sw_x + sw_w - sw_h * 0.5
        } else {
            sw_x + sw_h * 0.5
        };
        let thumb_cy = sw_y + sw_h * 0.5;
        self.draw_list.circle(
            thumb_cx,
            thumb_cy,
            thumb_r,
            if checked { pal.accent_on } else { 0xFFE2_E8F0 },
            0,
            0.0,
        );

        self.hit_boxes.push(HitBox {
            x,
            y,
            w,
            h: row_h,
            id,
            stops: 0,
            pinned: false,
        });
        y + row_h
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_segmented(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        label: StrId,
        options: &[StrId],
        selected: i32,
        id: ControlId,
        pal: &ThemePalette,
    ) -> f32 {
        self.draw_list.text(
            x,
            y + self.dp(11.0),
            w,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            label,
        );
        let bar_y = y + self.dp(18.0);
        let bar_h = self.dp(40.0);

        self.draw_list.round_rect(
            x,
            bar_y,
            w,
            bar_h,
            self.dp(12.0),
            pal.track_bg,
            pal.card_stroke,
            self.dp(1.0),
        );

        let count = options.len().max(1);
        let seg_w = w / (count as f32);
        let pad_in = self.dp(3.0);

        let sel_clamped = selected.clamp(0, (count - 1) as i32) as usize;
        let sx = x + (sel_clamped as f32) * seg_w + pad_in;
        self.draw_list.round_rect(
            sx,
            bar_y + pad_in,
            (seg_w - pad_in * 2.0).max(self.dp(8.0)),
            bar_h - pad_in * 2.0,
            self.dp(9.0),
            pal.accent,
            0,
            0.0,
        );

        for (i, &opt_str) in options.iter().enumerate() {
            let cx = x + (i as f32 + 0.5) * seg_w;
            let is_sel = i == sel_clamped;
            self.draw_list.text(
                cx,
                bar_y + bar_h * 0.63,
                seg_w - self.dp(6.0),
                self.dp(11.5),
                if is_sel { pal.accent_on } else { pal.text_secondary },
                ALIGN_CENTER,
                WEIGHT_BOLD,
                opt_str,
            );
        }

        self.hit_boxes.push(HitBox {
            x,
            y: bar_y - self.dp(4.0),
            w,
            h: bar_h + self.dp(8.0),
            id,
            stops: count as i32,
            pinned: false,
        });
        bar_y + bar_h
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_slider(
        &mut self,
        x: f32,
        y: f32,
        w: f32,
        label: StrId,
        stops: &[StrId],
        selected: i32,
        id: ControlId,
        pal: &ThemePalette,
    ) -> f32 {
        self.draw_list.text(
            x,
            y + self.dp(11.0),
            w,
            self.dp(10.5),
            pal.text_muted,
            ALIGN_LEFT,
            WEIGHT_BOLD,
            label,
        );

        let track_y = y + self.dp(24.0);
        let track_h = self.dp(14.0);
        let thumb_r = self.dp(11.0);
        let inset = thumb_r + self.dp(2.0);
        let usable_w = (w - inset * 2.0).max(self.dp(40.0));
        let count = stops.len().max(2);
        let sel = selected.clamp(0, (count - 1) as i32);
        let frac = (sel as f32) / ((count - 1) as f32);
        let thumb_cx = x + inset + usable_w * frac;
        let track_cy = track_y + track_h * 0.5;

        // Inactive track
        self.draw_list.round_rect(
            x,
            track_y,
            w,
            track_h,
            track_h * 0.5,
            pal.track_bg,
            0,
            0.0,
        );
        // Active track fill
        let active_w = (thumb_cx - x + track_h * 0.35).clamp(track_h, w);
        self.draw_list.round_rect(
            x,
            track_y,
            active_w,
            track_h,
            track_h * 0.5,
            pal.accent,
            0,
            0.0,
        );

        // Discrete tick dots & labels
        let label_y = track_y + track_h + self.dp(17.0);
        for (i, &st_label) in stops.iter().enumerate() {
            let f = (i as f32) / ((count - 1) as f32);
            let tx = x + inset + usable_w * f;
            if i as i32 != sel {
                let dot_col = if (i as i32) < sel {
                    with_alpha(pal.accent_on, 0x80)
                } else {
                    with_alpha(pal.text_muted, 0xAA)
                };
                self.draw_list.circle(tx, track_cy, self.dp(2.2), dot_col, 0, 0.0);
            }
            let align = if i == 0 {
                ALIGN_LEFT
            } else if i == count - 1 {
                ALIGN_RIGHT
            } else {
                ALIGN_CENTER
            };
            let lx = if i == 0 {
                x
            } else if i == count - 1 {
                x + w
            } else {
                tx
            };
            self.draw_list.text(
                lx,
                label_y,
                usable_w / (count as f32 - 0.5),
                self.dp(10.0),
                if i as i32 == sel { pal.accent } else { pal.text_muted },
                align,
                if i as i32 == sel { WEIGHT_BOLD } else { WEIGHT_REGULAR },
                st_label,
            );
        }

        // Tactile thumb
        self.draw_list.circle(
            thumb_cx,
            track_cy,
            thumb_r,
            0xFFFF_FFFF,
            pal.accent,
            self.dp(2.5),
        );

        self.hit_boxes.push(HitBox {
            x,
            y: track_y - self.dp(10.0),
            w,
            h: track_h + self.dp(34.0),
            id,
            stops: count as i32,
            pinned: false,
        });

        label_y + self.dp(6.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ui::state::{UiActionId, TOUCH_DOWN, TOUCH_MOVE, TOUCH_UP};

    #[test]
    fn layout_generates_nonempty_commands_and_hits_record_button() {
        let mut ui = UiEngine::new();
        ui.set_viewport(1272.0, 2772.0, 3.0, 141.0, 131.0);
        ui.layout_and_draw();
        assert!(!ui.draw_list.as_bytes().is_empty());
        assert!(ui.max_scroll_y > 0.0);

        let rec = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnRecordStop)
            .copied()
            .expect("record button hit box missing");
        let cx = rec.x + rec.w * 0.5;
        let cy = rec.y + rec.h * 0.5;
        assert!(ui.handle_touch(TOUCH_DOWN, cx, cy, 100).is_empty());
        let acts = ui.handle_touch(TOUCH_UP, cx, cy, 140);
        assert_eq!(acts.len(), 1);
        assert_eq!(acts[0].id, UiActionId::TapRecordStop);
    }

    #[test]
    fn shizuku_and_touches_sit_below_the_overlay_and_make_room_for_its_note() {
        let mut ui = UiEngine::new();
        ui.set_viewport(1272.0, 2772.0, 3.0, 141.0, 131.0);
        ui.overlay_note_h = 60.0;
        ui.layout_and_draw();
        let top = |ui: &UiEngine, id| ui.hit_boxes.iter().find(|h| h.id == id).unwrap().y;
        let overlay = top(&ui, ControlId::SwitchStatsOverlay);
        let shizuku = top(&ui, ControlId::BtnShizuku);
        assert!(overlay < shizuku);
        assert!(shizuku < top(&ui, ControlId::SwitchShowTouches));

        let (gap, scroll) = (shizuku - overlay, ui.max_scroll_y);
        ui.overlay_note_h = 160.0;
        ui.layout_and_draw();
        let new_gap = top(&ui, ControlId::BtnShizuku) - top(&ui, ControlId::SwitchStatsOverlay);
        assert!((new_gap - gap - 100.0).abs() < 0.1);
        assert!((ui.max_scroll_y - scroll - 100.0).abs() < 0.1);
    }

    #[test]
    fn tapping_theme_and_dragging_slider_updates_state() {
        let mut ui = UiEngine::new();
        ui.set_viewport(1272.0, 2772.0, 3.0, 141.0, 131.0);
        ui.layout_and_draw();

        // Drag Resolution slider (visible near the top)
        ui.scroll_y = 200.0;
        ui.layout_and_draw();
        let res = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::ResolutionSlider)
            .copied()
            .unwrap();
        let ry = res.y + res.h * 0.5;
        ui.handle_touch(TOUCH_DOWN, res.x + 20.0, ry, 200);
        let drag_acts = ui.handle_touch(TOUCH_MOVE, res.x + res.w * 0.95, ry, 240);
        assert!(drag_acts.iter().any(|a| a.id == UiActionId::SetResolution && a.arg == 5));
        ui.handle_touch(TOUCH_UP, res.x + res.w * 0.95, ry, 260);

        // Scroll to the bottom and tap FROST theme card in Appearance
        ui.scroll_y = ui.max_scroll_y;
        ui.layout_and_draw();
        let frost = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::ThemeCard(1))
            .copied()
            .unwrap();
        ui.handle_touch(TOUCH_DOWN, frost.x + 20.0, frost.y + 20.0, 310);
        let acts = ui.handle_touch(TOUCH_UP, frost.x + 20.0, frost.y + 20.0, 350);
        assert_eq!(acts[0].id, UiActionId::SetTheme);
        assert_eq!(acts[0].arg, 1);
        assert_eq!(ui.settings.theme, UiTheme::Frost);
    }

    #[test]
    fn rtl_mirrors_hitboxes_and_a11y_exports_visible_nodes() {
        let mut ui = UiEngine::new();
        ui.set_viewport(1200.0, 2600.0, 3.0, 120.0, 120.0);
        ui.settings.codec = 1; // HEVC -> shows HDR switch
        ui.settings.audio_source = 3; // SYS+MIC -> shows Mix Balance
        ui.layout_and_draw();
        let ltr_rec = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnRecordings)
            .copied()
            .unwrap();
        let nodes = ui.visible_a11y_nodes();
        assert!(!nodes.is_empty() && nodes.len().is_multiple_of(5));
        assert!(ui.activate_a11y_node(ControlId::BtnRecordStop.a11y_id()).is_some());
        let cd_act = ui.activate_a11y_node(ControlId::CountdownSeg.a11y_id()).unwrap();
        assert_eq!(cd_act.id, UiActionId::SetCountdown);
        assert_eq!(cd_act.arg, 1);
        let so_act = ui.activate_a11y_node(ControlId::SwitchStopScreenOff.a11y_id()).unwrap();
        assert_eq!(so_act.id, UiActionId::SetStopOnScreenOff);
        assert_eq!(so_act.arg, 1);

        ui.settings.is_rtl = true;
        ui.layout_and_draw();
        let rtl_rec = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnRecordings)
            .copied()
            .unwrap();
        assert!((rtl_rec.x - (1200.0 - (ltr_rec.x + ltr_rec.w))).abs() < 0.5);
    }

    #[test]
    fn about_pill_opens_themed_modal_with_links_and_dismisses_cleanly() {
        let mut ui = UiEngine::new();
        ui.set_viewport(1200.0, 2600.0, 3.0, 120.0, 120.0);
        ui.settings.theme = UiTheme::Frost;
        ui.layout_and_draw();

        let about = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnAbout)
            .copied()
            .expect("ABOUT pill hit box missing");
        let ax = about.x + about.w * 0.5;
        let ay = about.y + about.h * 0.5;
        assert!(ui.handle_touch(TOUCH_DOWN, ax, ay, 10).is_empty());
        assert!(ui.handle_touch(TOUCH_UP, ax, ay, 40).is_empty());
        assert!(ui.about_open);

        ui.layout_and_draw();
        // While open, a11y only exposes modal buttons (GitHub, Ko-fi, Close)
        let modal_nodes = ui.visible_a11y_nodes();
        assert_eq!(modal_nodes.len(), 15);

        let gh = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnAboutGithub)
            .copied()
            .unwrap();
        ui.handle_touch(TOUCH_DOWN, gh.x + gh.w * 0.5, gh.y + gh.h * 0.5, 50);
        let gh_acts = ui.handle_touch(TOUCH_UP, gh.x + gh.w * 0.5, gh.y + gh.h * 0.5, 80);
        assert_eq!(gh_acts.len(), 1);
        assert_eq!(gh_acts[0].id, UiActionId::TapAboutGithub);

        let kofi = ui
            .hit_boxes
            .iter()
            .find(|h| h.id == ControlId::BtnAboutKofi)
            .copied()
            .unwrap();
        ui.handle_touch(TOUCH_DOWN, kofi.x + kofi.w * 0.5, kofi.y + kofi.h * 0.5, 90);
        let kofi_acts = ui.handle_touch(TOUCH_UP, kofi.x + kofi.w * 0.5, kofi.y + kofi.h * 0.5, 120);
        assert_eq!(kofi_acts.len(), 1);
        assert_eq!(kofi_acts[0].id, UiActionId::TapAboutKofi);

        // Tapping backdrop outside the modal dismisses it
        ui.handle_touch(TOUCH_DOWN, 20.0, 20.0, 130);
        ui.handle_touch(TOUCH_UP, 20.0, 20.0, 160);
        assert!(!ui.about_open);
    }
}
