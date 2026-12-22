//! Style noir et blanc de ReBoy et petits éléments d'interface.

use eframe::egui::{self, pos2, vec2, Align2, Color32, CornerRadius, FontFamily, FontId, Rect, Response, Sense, Stroke, StrokeKind, Ui};

pub const BLACK: Color32 = Color32::BLACK;
pub const SURFACE: Color32 = Color32::from_rgb(0x0D, 0x0D, 0x0D);
pub const SURFACE_HIGH: Color32 = Color32::from_rgb(0x1A, 0x1A, 0x1A);
pub const LINE: Color32 = Color32::from_rgb(0x33, 0x33, 0x33);
pub const MUTED: Color32 = Color32::from_rgb(0x9E, 0x9E, 0x9E);
pub const WHITE: Color32 = Color32::WHITE;

const R: [&str; 7] = ["XXXX.", "X...X", "X...X", "XXXX.", "X.X..", "X..X.", "X...X"];

pub fn apply_style(ctx: &egui::Context) {
    ctx.set_theme(egui::Theme::Dark);
    ctx.all_styles_mut(|s| {
        let v = &mut s.visuals;
        v.panel_fill = BLACK;
        v.window_fill = SURFACE;
        v.extreme_bg_color = SURFACE_HIGH;
        v.override_text_color = None;
        v.selection.bg_fill = WHITE;
        v.selection.stroke = Stroke::new(1.0, BLACK);
        let round = CornerRadius::same(8);
        for (w, fill, line, text) in [
            (&mut v.widgets.noninteractive, SURFACE, LINE, WHITE),
            (&mut v.widgets.inactive, SURFACE_HIGH, LINE, WHITE),
            (&mut v.widgets.hovered, Color32::from_gray(0x2A), WHITE, WHITE),
            (&mut v.widgets.active, Color32::from_gray(0x3A), WHITE, WHITE),
            (&mut v.widgets.open, SURFACE_HIGH, WHITE, WHITE),
        ] {
            w.bg_fill = fill;
            w.weak_bg_fill = fill;
            w.bg_stroke = Stroke::new(1.0, line);
            w.fg_stroke = Stroke::new(1.0, text);
            w.corner_radius = round;
            w.expansion = 0.0;
        }
        s.spacing.item_spacing = vec2(10.0, 10.0);
        s.spacing.button_padding = vec2(14.0, 8.0);
        s.spacing.slider_width = 220.0;
        for (style, size) in [
            (egui::TextStyle::Body, 15.0),
            (egui::TextStyle::Button, 15.0),
            (egui::TextStyle::Small, 12.0),
            (egui::TextStyle::Heading, 24.0),
        ] {
            s.text_styles.insert(style, FontId::proportional(size));
        }
    });
}

/// Le « R » en pixels, noir sur carré blanc.
pub fn logo(ui: &mut Ui, size: f32) -> Response {
    let (rect, res) = ui.allocate_exact_size(vec2(size, size), Sense::click());
    let p = ui.painter();
    p.rect_filled(rect, size * 0.18, WHITE);
    let cell = size * 0.6 / 7.0;
    let min = rect.center() - vec2(cell * 2.5, cell * 3.5);
    for (y, row) in R.iter().enumerate() {
        for (x, _) in row.char_indices().filter(|(_, c)| *c == 'X') {
            p.rect_filled(Rect::from_min_size(min + vec2(x as f32, y as f32) * cell, vec2(cell + 0.5, cell + 0.5)), 0.0, BLACK);
        }
    }
    res
}

/// Icône de la fenêtre et de la barre des tâches.
pub fn icon() -> egui::IconData {
    const N: usize = 64;
    let mut rgba = vec![255u8; N * N * 4];
    for (y, row) in R.iter().enumerate() {
        for (x, _) in row.char_indices().filter(|(_, c)| *c == 'X') {
            for py in 0..6 {
                for px in 0..6 {
                    let i = ((11 + y * 6 + py) * N + 17 + x * 6 + px) * 4;
                    rgba[i..i + 3].fill(0);
                }
            }
        }
    }
    egui::IconData { rgba, width: N as u32, height: N as u32 }
}

pub fn mono(size: f32) -> FontId {
    FontId::new(size, FontFamily::Monospace)
}

/// Bouton blanc, pour l'action principale.
pub fn primary(ui: &mut Ui, text: &str) -> Response {
    let r = ui.add(egui::Button::new(egui::RichText::new(text).color(BLACK)).fill(WHITE));
    focus_ring(ui, &r);
    r
}

/// Contour blanc bien visible quand on navigue au clavier ou à la manette.
pub fn focus_ring(ui: &Ui, r: &Response) {
    if r.has_focus() {
        ui.painter().rect_stroke(r.rect.expand(3.0), 10.0, Stroke::new(2.0, WHITE), StrokeKind::Outside);
        r.scroll_to_me(None);
    }
}

/// Carte d'un jeu : jaquette carrée, puis le titre.
pub fn card(ui: &mut Ui, size: f32, title: &str, tag: &str, cover: Option<&egui::TextureHandle>) -> Response {
    let (rect, res) = ui.allocate_exact_size(vec2(size, size + 40.0), Sense::click());
    if !ui.is_rect_visible(rect) {
        return res;
    }
    let art = Rect::from_min_size(rect.min, vec2(size, size));
    let lit = res.hovered() || res.has_focus();
    let p = ui.painter();
    p.rect_filled(art, 10.0, if lit { Color32::from_gray(0x24) } else { SURFACE_HIGH });
    cover_art(ui, art, title, tag, cover);
    let p = ui.painter();
    p.rect_stroke(art, 10.0, if lit { Stroke::new(2.5, WHITE) } else { Stroke::new(1.0, LINE) }, StrokeKind::Inside);
    let color = if lit { WHITE } else { Color32::from_gray(0xCC) };
    let job = egui::text::LayoutJob {
        wrap: egui::text::TextWrapping { max_width: size, max_rows: 2, ..Default::default() },
        ..egui::text::LayoutJob::simple(title.into(), FontId::proportional(13.5), color, size)
    };
    let galley = ui.painter().layout_job(job);
    ui.painter().galley(pos2(art.left(), art.bottom() + 6.0), galley, color);
    if res.has_focus() {
        res.scroll_to_me(None);
    }
    res.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn cover_art(ui: &Ui, art: Rect, title: &str, tag: &str, cover: Option<&egui::TextureHandle>) {
    let p = ui.painter();
    match cover {
        Some(t) => {
            let s = t.resolution_vec2();
            let k = ((art.width() - 12.0) / s.x).min((art.height() - 12.0) / s.y);
            let uv = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
            p.image(t.id(), Rect::from_center_size(art.center(), s * k), uv, WHITE);
        }
        None => {
            p.text(art.center_top() + vec2(0.0, 12.0), Align2::CENTER_TOP, tag, mono(13.0), MUTED);
            let galley = p.layout(title.into(), FontId::proportional(16.0), WHITE, art.width() - 24.0);
            let pos = art.center() - galley.size() / 2.0;
            p.with_clip_rect(art.shrink(8.0)).galley(pos, galley, WHITE);
        }
    }
}

/// Choix parmi quelques valeurs, sous forme de boutons côte à côte. Vrai si la valeur a changé.
pub fn choice<T: Copy + PartialEq>(ui: &mut Ui, label: &str, value: &mut T, items: &[(T, String)]) -> bool {
    let old = *value;
    row(ui, label, |ui| {
        for (v, text) in items {
            let on = *value == *v;
            let b = egui::Button::new(egui::RichText::new(text).color(if on { BLACK } else { WHITE })).fill(if on { WHITE } else { SURFACE_HIGH });
            let r = ui.add(b);
            focus_ring(ui, &r);
            if r.clicked() {
                *value = *v;
            }
        }
    });
    old != *value
}

pub fn toggle(ui: &mut Ui, label: &str, value: &mut bool) -> bool {
    choice(ui, label, value, &[(true, "Oui".into()), (false, "Non".into())])
}

pub fn slider(ui: &mut Ui, label: &str, value: &mut u32, range: std::ops::RangeInclusive<u32>, unit: &str) -> bool {
    let mut changed = false;
    row(ui, label, |ui| {
        let r = ui.add(egui::Slider::new(value, range).suffix(unit));
        changed = r.changed();
    });
    changed
}

pub fn row<R>(ui: &mut Ui, label: &str, content: impl FnOnce(&mut Ui) -> R) -> R {
    ui.horizontal_wrapped(|ui| {
        let width = 210.0f32.min(ui.available_width() * 0.4);
        ui.allocate_ui_with_layout(vec2(width, 34.0), egui::Layout::left_to_right(egui::Align::Center), |ui| {
            ui.set_min_width(width);
            ui.label(egui::RichText::new(label).color(MUTED));
        });
        content(ui)
    })
    .inner
}
