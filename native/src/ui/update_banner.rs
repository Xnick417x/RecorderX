use crate::ui::commands::{StrId, ALIGN_LEFT, WEIGHT_BOLD, WEIGHT_REGULAR};
use crate::ui::state::{ControlId, HitBox, UiEngine};
use crate::ui::theme::{with_alpha, ThemePalette};

const TOP_GAP_DP: f32 = 10.0;
const HEIGHT_DP: f32 = 48.0;
const CLOSE_W_DP: f32 = 48.0;

#[derive(Clone, Copy)]
struct Bounds {
    x: f32,
    y: f32,
    w: f32,
    h: f32,
}

impl UiEngine {
    pub(super) fn update_banner_space(&self) -> f32 {
        if self.settings.update_available {
            self.dp(TOP_GAP_DP + HEIGHT_DP)
        } else {
            0.0
        }
    }

    pub(super) fn draw_update_banner(&mut self, dock_y: f32, pal: &ThemePalette) {
        if !self.settings.update_available {
            return;
        }
        let banner = self.banner_bounds(dock_y);
        let close_w = self.dp(CLOSE_W_DP);
        let close = Bounds { x: banner.x + banner.w - close_w, w: close_w, ..banner };
        let open = Bounds { w: banner.w - close_w, ..banner };

        self.draw_banner_card(banner, pal);
        self.draw_banner_text(open, pal);
        self.draw_banner_cross(close, pal);
        self.push_banner_hit_box(open, ControlId::BtnUpdate);
        self.push_banner_hit_box(close, ControlId::BtnUpdateClose);
    }

    fn banner_bounds(&self, dock_y: f32) -> Bounds {
        let pad = self.dp(16.0);
        Bounds {
            x: pad,
            y: dock_y + self.dp(TOP_GAP_DP),
            w: self.width - pad * 2.0,
            h: self.dp(HEIGHT_DP),
        }
    }

    fn draw_banner_card(&mut self, b: Bounds, pal: &ThemePalette) {
        let pressed = self.pressed_control == Some(ControlId::BtnUpdate);
        let fill = with_alpha(pal.accent, if pressed { 0x4A } else { 0x2A });
        let stroke = with_alpha(pal.accent, 0x99);
        self.draw_list
            .round_rect(b.x, b.y, b.w, b.h, self.dp(13.0), fill, stroke, self.dp(1.0));
    }

    fn draw_banner_text(&mut self, b: Bounds, pal: &ThemePalette) {
        let x = b.x + self.dp(14.0);
        let max_w = b.w - self.dp(14.0);
        let title_y = b.y + self.dp(20.0);
        let hint_y = b.y + self.dp(36.0);
        let (title_size, hint_size) = (self.dp(13.0), self.dp(11.0));
        self.draw_list
            .text(x, title_y, max_w, title_size, pal.accent, ALIGN_LEFT, WEIGHT_BOLD, StrId::UpdateTitle);
        self.draw_list
            .text(x, hint_y, max_w, hint_size, pal.text_muted, ALIGN_LEFT, WEIGHT_REGULAR, StrId::UpdateHint);
    }

    fn draw_banner_cross(&mut self, b: Bounds, pal: &ThemePalette) {
        let (cx, cy) = (b.x + b.w * 0.5, b.y + b.h * 0.5);
        let arm = self.dp(5.0);
        let stroke = self.dp(1.8);
        self.draw_list
            .line(cx - arm, cy - arm, cx + arm, cy + arm, pal.text_muted, stroke);
        self.draw_list
            .line(cx - arm, cy + arm, cx + arm, cy - arm, pal.text_muted, stroke);
    }

    fn push_banner_hit_box(&mut self, b: Bounds, id: ControlId) {
        self.hit_boxes.push(HitBox { x: b.x, y: b.y, w: b.w, h: b.h, id, stops: 0, pinned: true });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ui::state::{UiActionId, TOUCH_DOWN, TOUCH_UP};

    fn engine(update_available: bool) -> UiEngine {
        let mut ui = UiEngine::new();
        ui.set_viewport(1272.0, 2772.0, 3.0, 141.0, 131.0);
        ui.settings.update_available = update_available;
        ui.layout_and_draw();
        ui
    }

    fn hit_box(ui: &UiEngine, id: ControlId) -> Option<HitBox> {
        ui.hit_boxes.iter().find(|h| h.id == id).copied()
    }

    fn tap(ui: &mut UiEngine, id: ControlId) -> Vec<UiActionId> {
        let hb = hit_box(ui, id).unwrap();
        let (x, y) = (hb.x + hb.w * 0.5, hb.y + hb.h * 0.5);
        ui.handle_touch(TOUCH_DOWN, x, y, 100);
        ui.handle_touch(TOUCH_UP, x, y, 140).iter().map(|a| a.id).collect()
    }

    #[test]
    fn banner_is_hidden_without_an_update() {
        let ui = engine(false);
        assert!(hit_box(&ui, ControlId::BtnUpdate).is_none());
        assert!(hit_box(&ui, ControlId::BtnUpdateClose).is_none());
    }

    #[test]
    fn banner_sits_above_the_record_button_without_moving_it() {
        let without = hit_box(&engine(false), ControlId::BtnRecordStop).unwrap();
        let ui = engine(true);
        let record = hit_box(&ui, ControlId::BtnRecordStop).unwrap();
        let open = hit_box(&ui, ControlId::BtnUpdate).unwrap();
        let close = hit_box(&ui, ControlId::BtnUpdateClose).unwrap();
        assert!((record.y - without.y).abs() < 0.01);
        assert!(open.y >= ui.body_bottom && open.y + open.h < record.y);
        assert!((close.x + close.w - (record.x + record.w)).abs() < 0.01);
    }

    #[test]
    fn banner_taps_open_the_store_or_dismiss() {
        let mut ui = engine(true);
        assert_eq!(tap(&mut ui, ControlId::BtnUpdate), [UiActionId::TapUpdate]);
        assert_eq!(tap(&mut ui, ControlId::BtnUpdateClose), [UiActionId::DismissUpdate]);
    }

    #[test]
    fn close_button_moves_to_the_left_in_rtl() {
        let mut ui = engine(true);
        ui.settings.is_rtl = true;
        ui.layout_and_draw();
        let open = hit_box(&ui, ControlId::BtnUpdate).unwrap();
        let close = hit_box(&ui, ControlId::BtnUpdateClose).unwrap();
        assert!(close.x < open.x);
    }
}
