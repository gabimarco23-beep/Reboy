//! Style noir et blanc de ReBoy et petits éléments d'interface.

use eframe::egui::{self, pos2, vec2, Align2, Color32, CornerRadius, FontFamily, FontId, Painter, Pos2, Rect, Response, Sense, Stroke, StrokeKind, Ui, Vec2};
use std::sync::Arc;

pub const BLACK: Color32 = Color32::BLACK;
pub const SURFACE: Color32 = Color32::from_rgb(0x0D, 0x0D, 0x0D);
pub const SURFACE_HIGH: Color32 = Color32::from_rgb(0x1A, 0x1A, 0x1A);
pub const LINE: Color32 = Color32::from_rgb(0x33, 0x33, 0x33);
pub const MUTED: Color32 = Color32::from_rgb(0x9E, 0x9E, 0x9E);
pub const WHITE: Color32 = Color32::WHITE;

const R: [&str; 7] = ["XXXX.", "X...X", "X...X", "XXXX.", "X.X..", "X..X.", "X...X"];

/// Lettres 5 × 7 pixels du logo et du fond « REBOY ».
pub fn letter(c: char) -> &'static [&'static str] {
    match c {
        'R' => &R,
        'E' => &["XXXXX", "X....", "X....", "XXXX.", "X....", "X....", "XXXXX"],
        'B' => &["XXXX.", "X...X", "X...X", "XXXX.", "X...X", "X...X", "XXXX."],
        'O' => &[".XXX.", "X...X", "X...X", "X...X", "X...X", "X...X", ".XXX."],
        'Y' => &["X...X", "X...X", ".X.X.", "..X..", "..X..", "..X..", "..X.."],
        _ => &[],
    }
}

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

/// Texte sur une ligne, coupé par « … » s'il dépasse.
pub fn one_line(p: &Painter, text: &str, font: FontId, color: Color32, width: f32) -> Arc<egui::Galley> {
    let mut job = egui::text::LayoutJob::simple_singleline(text.into(), font, color);
    job.wrap = egui::text::TextWrapping::truncate_at_width(width);
    p.layout_job(job)
}

/// Contour « cartouche » : coins arrondis et coin haut droit coupé en biais.
pub fn cartridge_outline(r: Rect, cut: f32, corner: f32) -> Vec<Pos2> {
    let mut pts = vec![pos2(r.right() - cut, r.top()), pos2(r.right(), r.top() + cut)];
    let mut arc = |center: Pos2, from: f32| {
        for i in 0..=6 {
            pts.push(center + Vec2::angled((from + i as f32 * 15.0).to_radians()) * corner);
        }
    };
    arc(r.right_bottom() - vec2(corner, corner), 0.0);
    arc(r.left_bottom() + vec2(corner, -corner), 90.0);
    arc(r.left_top() + vec2(corner, corner), 180.0);
    pts
}

pub fn cartridge_size(width: f32) -> Vec2 {
    vec2(width, width * 1.19)
}

/// Carte de jeu en forme de cartouche : rainures, jaquette, puis console et favori.
/// `highlight` (0 à 1) éclaircit le bord quand la carte est choisie.
#[allow(clippy::too_many_arguments)]
pub fn cartridge(p: &Painter, r: Rect, title: &str, tag: &str, cover: Option<&egui::TextureHandle>, highlight: f32, badge: Option<&str>, favorite: bool) {
    let k = r.width() / 300.0;
    let fill = Color32::from_gray((0x1A as f32 + 10.0 * highlight) as u8);
    let line = Color32::from_gray((0x33 as f32 + 204.0 * highlight) as u8);
    let outline = cartridge_outline(r, 26.0 * k.max(0.55), 12.0 * k.max(0.6));
    p.add(egui::Shape::convex_polygon(outline, fill, Stroke::new(if highlight > 0.5 { 3.0 } else { 1.0 }, line)));
    let pad = 14.0 * k;
    for i in 0..3 {
        let y = r.top() + pad + i as f32 * 5.0 * k;
        p.rect_filled(Rect::from_min_size(pos2(r.left() + pad, y), vec2((r.width() - 2.0 * pad) * 0.55, 2.2 * k)), 0.0, LINE);
    }
    let side = r.width() - 2.0 * pad;
    let art = Rect::from_min_size(pos2(r.left() + pad, r.top() + pad + 20.0 * k), vec2(side, side));
    p.rect_filled(art, 6.0 * k, BLACK);
    art_or_title(p, art, title, "", cover, (20.0 * k).max(12.0).round());
    if let Some(b) = badge {
        let g = p.layout_no_wrap(b.into(), mono((13.0 * k).max(8.0).round()), BLACK);
        let tag = Rect::from_min_size(art.left_bottom() + vec2(6.0, -6.0 - g.size().y - 6.0), g.size() + vec2(14.0, 6.0));
        p.rect_filled(tag, 4.0, WHITE);
        p.galley(tag.center() - g.size() / 2.0, g, BLACK);
    }
    let y = (art.bottom() + r.bottom()) / 2.0;
    let size = (13.0 * k).max(9.0).round();
    let h = chip_size(p, tag, size).y;
    chip(p, pos2(art.left(), y - h / 2.0), tag, size);
    if favorite {
        p.text(pos2(art.right(), y), Align2::RIGHT_CENTER, "★", FontId::proportional((24.0 * k).max(13.0).round()), WHITE);
    }
}

pub fn chip_size(p: &Painter, text: &str, size: f32) -> Vec2 {
    p.layout_no_wrap(text.into(), mono(size), WHITE).size() + vec2(12.0, 4.0)
}

/// Petite pastille avec le nom de la console.
pub fn chip(p: &Painter, min: Pos2, text: &str, size: f32) {
    let g = p.layout_no_wrap(text.into(), mono(size), WHITE);
    let r = Rect::from_min_size(min, g.size() + vec2(12.0, 4.0));
    p.rect_stroke(r, 3.0, Stroke::new(1.0, WHITE), StrokeKind::Inside);
    p.galley(r.center() - g.size() / 2.0, g, WHITE);
}

/// Avatar de profil : motif 5 × 5 symétrique tiré de son numéro.
pub fn avatar(ui: &mut Ui, avatar: i64, size: f32) -> Response {
    let (rect, res) = ui.allocate_exact_size(vec2(size, size), Sense::click());
    let p = ui.painter();
    p.circle_filled(rect.center(), size / 2.0, WHITE);
    let cell = size * 0.56 / 5.0;
    let min = rect.center() - vec2(cell, cell) * 2.5;
    for (x, y) in avatar_cells(avatar) {
        p.rect_filled(Rect::from_min_size(min + vec2(x as f32, y as f32) * cell, vec2(cell + 0.3, cell + 0.3)), 0.0, BLACK);
    }
    focus_ring(ui, &res);
    res.on_hover_cursor(egui::CursorIcon::PointingHand)
}

fn avatar_cells(avatar: i64) -> Vec<(i32, i32)> {
    let mut seed = avatar.wrapping_mul(2_654_435_761).wrapping_add(12_345);
    let mut cells = vec![];
    for y in 0..5 {
        for x in 0..3 {
            seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345) & 0x7fff_ffff;
            // Pas le bit de poids faible : il alterne toujours, tous les motifs seraient pareils
            if seed >> 16 & 1 == 0 {
                cells.extend([(x, y), (4 - x, y)]);
            }
        }
    }
    cells
}

/// Ligne d'un menu, sur toute la largeur.
pub fn menu_item(ui: &mut Ui, icon: &str, text: &str, selected: bool) -> Response {
    let (rect, res) = ui.allocate_exact_size(vec2(ui.available_width(), 46.0), Sense::click());
    let lit = res.has_focus() || res.hovered();
    let p = ui.painter();
    if lit || selected {
        p.rect_filled(rect, 12.0, WHITE.gamma_multiply(if lit { 0.16 } else { 0.10 }));
    }
    if res.has_focus() {
        p.rect_stroke(rect, 12.0, Stroke::new(2.5, WHITE), StrokeKind::Inside);
        res.scroll_to_me(None);
    }
    p.text(pos2(rect.left() + 28.0, rect.center().y), Align2::CENTER_CENTER, icon, FontId::proportional(19.0), WHITE);
    let g = one_line(p, text, FontId::proportional(16.0), WHITE, rect.width() - 66.0);
    p.galley(pos2(rect.left() + 54.0, rect.center().y - g.size().y / 2.0), g, WHITE);
    res.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn cover_art(ui: &Ui, art: Rect, title: &str, tag: &str, cover: Option<&egui::TextureHandle>) {
    art_or_title(ui.painter(), art, title, tag, cover, 16.0);
}

fn art_or_title(p: &Painter, art: Rect, title: &str, tag: &str, cover: Option<&egui::TextureHandle>, size: f32) {
    match cover {
        Some(t) => {
            let s = t.resolution_vec2();
            let k = ((art.width() - 12.0) / s.x).min((art.height() - 12.0) / s.y);
            let uv = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
            p.image(t.id(), Rect::from_center_size(art.center(), s * k), uv, WHITE);
        }
        None => {
            p.text(art.center_top() + vec2(0.0, 12.0), Align2::CENTER_TOP, tag, mono(13.0), MUTED);
            let galley = p.layout(title.into(), FontId::proportional(size), WHITE, art.width() - 16.0);
            let pos = art.center() - galley.size() / 2.0;
            p.with_clip_rect(art.shrink(4.0)).galley(pos, galley, WHITE);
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

/// Comme `toggle`, avec le nom au-dessus : pour les menus étroits.
pub fn stacked_toggle(ui: &mut Ui, label: &str, value: &mut bool) -> bool {
    let old = *value;
    ui.horizontal(|ui| {
        ui.allocate_ui_with_layout(vec2(190.0, 34.0), egui::Layout::left_to_right(egui::Align::Center), |ui| {
            ui.set_min_width(190.0);
            ui.label(egui::RichText::new(label).color(MUTED));
        });
        let b = egui::Button::new(egui::RichText::new(if *value { "Oui" } else { "Non" }).color(if *value { BLACK } else { WHITE })).fill(if *value { WHITE } else { SURFACE_HIGH });
        let r = ui.add_sized(vec2(70.0, 34.0), b);
        focus_ring(ui, &r);
        if r.clicked() {
            *value = !*value;
        }
    });
    old != *value
}

/// Comme [`slider`], par paliers de `step`.
pub fn steps(ui: &mut Ui, label: &str, value: &mut u32, range: std::ops::RangeInclusive<u32>, step: u32, unit: &str) -> bool {
    let mut changed = false;
    row(ui, label, |ui| {
        changed = ui.add(egui::Slider::new(value, range).step_by(step as f64).suffix(unit)).changed();
    });
    changed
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
