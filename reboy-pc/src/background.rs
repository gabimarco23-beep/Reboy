//! Fonds animés de l'accueil, les mêmes que sur le téléphone (ui/components/AnimatedBackground.kt).

use crate::settings::Background;
use crate::ui::{self as w, letter};
use eframe::egui::{self, pos2, vec2, Color32, Mesh, Painter, Rect, Shape, Stroke};

const WORD: &str = "REBOY";
const COLUMNS: usize = WORD.len() * 6 - 1;
const STAGGER: f64 = 0.045;
const FALL: f64 = 0.42;
const HOLD: f64 = 9.0;
const FADE: f64 = 0.9;

/// Cases pleines du mot : colonne, ligne.
fn cells(word: &str) -> Vec<(usize, usize)> {
    word.chars()
        .enumerate()
        .flat_map(|(i, c)| {
            letter(c).iter().enumerate().flat_map(move |(y, row)| row.char_indices().filter(|(_, c)| *c == 'X').map(move |(x, _)| (i * 6 + x, y)))
        })
        .collect()
}

/// `image` : fond personnel, et vrai si c'est une image fixe.
pub fn paint(p: &Painter, rect: Rect, style: Background, image: Option<(&egui::TextureHandle, bool)>, time: f64) {
    p.rect_filled(rect, 0.0, w::BLACK);
    match style {
        Background::Cubes => cubes(p, rect, time),
        Background::Grid => grid(p, rect, time),
        Background::Stars => stars(p, rect, time),
        Background::Image => {
            if let Some((t, still)) = image {
                // Zoom lent pour les images fixes ; un GIF ou une vidéo bouge déjà
                let zoom = if still { 1.05 + (time / 6.0).sin() as f32 * 0.05 } else { 1.0 };
                cover(p, rect, t, zoom);
            }
        }
        Background::None => return,
    }
    // Voile pour garder les textes lisibles
    let mut veil = Mesh::default();
    for (pos, a) in [(rect.left_top(), 0.35), (rect.right_top(), 0.35), (rect.left_bottom(), 0.85), (rect.right_bottom(), 0.85)] {
        veil.colored_vertex(pos, Color32::from_black_alpha((a * 255.0) as u8));
    }
    veil.add_triangle(0, 1, 2);
    veil.add_triangle(1, 2, 3);
    p.add(Shape::mesh(veil));
}

/// Image qui remplit tout le rectangle, sans déformation.
pub fn cover(p: &Painter, rect: Rect, t: &egui::TextureHandle, zoom: f32) {
    let s = t.resolution_vec2();
    let k = (rect.width() / s.x).max(rect.height() / s.y) * zoom;
    let seen = rect.size() / (s * k);
    let uv = Rect::from_center_size(pos2(0.5, 0.5), seen);
    p.image(t.id(), rect, uv, w::WHITE);
}

fn cubes(p: &Painter, rect: Rect, time: f64) {
    // Colonne par colonne, de bas en haut, comme des cubes qu'on empile
    let mut cells = cells(WORD);
    cells.sort_by_key(|(x, y)| (*x, 7 - y));
    let built = cells.len() as f64 * STAGGER + FALL;
    let t = time % (built + HOLD + FADE);
    let cell = (rect.width() * 0.72 / COLUMNS as f32).min(rect.height() * 0.34 / 7.0);
    let origin = pos2(rect.center().x - cell * COLUMNS as f32 / 2.0, rect.top() + rect.height() * 0.30);
    let fade = if t > built + HOLD { 1.0 - ((t - built - HOLD) / FADE) as f32 } else { 1.0 };
    let float = if t > built { ((t - built) / 0.9).sin() as f32 * cell * 0.06 } else { 0.0 };
    for (i, (cx, cy)) in cells.iter().enumerate() {
        let at = ((t - i as f64 * STAGGER) / FALL) as f32;
        if at < 0.0 {
            break;
        }
        let e = 1.0 - (1.0 - at.min(1.0)).powi(3);
        let pos = origin + vec2(*cx as f32 * cell, *cy as f32 * cell - (1.0 - e) * rect.height() * 0.5 + float);
        cube(p, pos, cell * 0.92, cell * 0.28, e * fade.clamp(0.0, 1.0));
    }
}

fn cube(p: &Painter, o: egui::Pos2, s: f32, d: f32, alpha: f32) {
    let quad = |a: [egui::Vec2; 4], gray: u8| Shape::convex_polygon(a.map(|v| o + v).to_vec(), Color32::from_gray(gray).gamma_multiply(alpha), Stroke::NONE);
    p.add(quad([vec2(0.0, 0.0), vec2(d, -d), vec2(s + d, -d), vec2(s, 0.0)], 0xBD));
    p.add(quad([vec2(s, 0.0), vec2(s + d, -d), vec2(s + d, s - d), vec2(s, s)], 0x5E));
    p.rect_filled(Rect::from_min_size(o, vec2(s, s)), 0.0, w::WHITE.gamma_multiply(alpha));
}

fn grid(p: &Painter, r: Rect, time: f64) {
    let line = Stroke::new(1.5, w::WHITE.gamma_multiply(0.18));
    let horizon = r.top() + r.height() * 0.45;
    let shift = ((time % 2.0) / 2.0) as f32;
    for i in 0..15 {
        let z = (i as f32 + shift) / 14.0;
        let y = horizon + (r.bottom() - horizon) * z * z;
        p.line_segment([pos2(r.left(), y), pos2(r.right(), y)], line);
    }
    for i in -12..=12 {
        let x = i as f32 * r.width();
        p.line_segment([pos2(r.center().x + x * 0.02, horizon), pos2(r.center().x + x * 0.18, r.bottom())], line);
    }
}

fn stars(p: &Painter, r: Rect, time: f64) {
    for i in 0..90 {
        let speed = 1 + i % 3;
        let x = (i * 73 % 100) as f32 / 100.0;
        let y = ((i * 37 % 100) as f64 / 100.0 + time / 20.0 * speed as f64).fract() as f32;
        let size = 2.0 * speed as f32;
        p.rect_filled(Rect::from_min_size(r.min + r.size() * vec2(x, y), vec2(size, size)), 0.0, w::WHITE.gamma_multiply(0.25 * speed as f32));
    }
}

/// Démarrage : le « R » se construit cube par cube, puis tout s'agrandit et s'efface. Faux quand c'est fini.
pub fn intro(p: &Painter, rect: Rect, t: f32) -> bool {
    const BUILD: f32 = 0.95;
    const WAIT: f32 = 0.38;
    const LEAVE: f32 = 0.42;
    let exit = ((t - BUILD - WAIT) / LEAVE).clamp(0.0, 1.0);
    let mut p = p.clone();
    p.set_opacity(1.0 - exit);
    p.rect_filled(rect, 0.0, w::BLACK);
    let scale = 1.0 + exit * 0.5;
    let cell = 20.0 * scale;
    let origin = rect.center() + vec2(-2.5 * cell, -4.6 * cell);
    let cells = cells("R");
    let build = (t / BUILD).min(1.0);
    for (i, (x, y)) in cells.iter().enumerate() {
        let k = ((build * (cells.len() as f32 + 5.0) - i as f32) / 5.0).clamp(0.0, 1.0);
        let u = k - 1.0;
        let eased = 1.0 + 2.70158 * u * u * u + 1.70158 * u * u; // dépasse un peu puis revient
        let pos = origin + vec2(*x as f32 * cell, *y as f32 * cell - (1.0 - eased) * cell * 5.0);
        p.rect_filled(Rect::from_min_size(pos, vec2(cell, cell)).shrink(cell * 0.08), 0.0, w::WHITE.gamma_multiply(k));
    }
    let name = ((build - 0.6) / 0.4).clamp(0.0, 1.0);
    p.text(origin + vec2(2.5 * cell, 8.6 * cell), egui::Align2::CENTER_CENTER, "R E B O Y", w::mono((28.0 * scale).round()), w::WHITE.gamma_multiply(name));
    exit < 1.0
}
