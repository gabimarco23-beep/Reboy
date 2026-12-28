//! Le GamePad de la Wii U dessiné avec les touches du clavier, pour les voir toutes d'un coup d'œil.

use super::*;
use crate::settings::Controls;
use egui::Vec2;

const BODY: Color32 = Color32::from_rgb(28, 30, 36);
/// Taille du dessin ; il est ensuite mis à l'échelle.
const SIZE: Vec2 = vec2(1000.0, 480.0);

/// Où se trouve chaque bouton, et ce qui est écrit dessus.
const PLACES: [(Button, f32, f32, &str); 24] = [
    (Button::ZL, 90.0, 34.0, "ZL"),
    (Button::L, 230.0, 34.0, "L"),
    (Button::R, 770.0, 34.0, "R"),
    (Button::ZR, 910.0, 34.0, "ZR"),
    (Button::LeftUp, 140.0, 104.0, ""),
    (Button::LeftLeft, 62.0, 162.0, ""),
    (Button::L3, 140.0, 162.0, "Clic"),
    (Button::LeftRight, 218.0, 162.0, ""),
    (Button::LeftDown, 140.0, 220.0, ""),
    (Button::RightUp, 860.0, 104.0, ""),
    (Button::RightLeft, 782.0, 162.0, ""),
    (Button::R3, 860.0, 162.0, "Clic"),
    (Button::RightRight, 938.0, 162.0, ""),
    (Button::RightDown, 860.0, 220.0, ""),
    (Button::Up, 140.0, 316.0, ""),
    (Button::Left, 62.0, 372.0, ""),
    (Button::Right, 218.0, 372.0, ""),
    (Button::Down, 140.0, 428.0, ""),
    (Button::X, 860.0, 316.0, "X"),
    (Button::Y, 782.0, 372.0, "Y"),
    (Button::A, 938.0, 372.0, "A"),
    (Button::B, 860.0, 428.0, "B"),
    (Button::Select, 400.0, 432.0, "−"),
    (Button::Start, 600.0, 432.0, "+"),
];

/// Dessine le GamePad sur `width` points. Renvoie le bouton cliqué.
pub fn game_pad(ui: &mut Ui, controls: &Controls, width: f32, waiting: Option<Button>) -> Option<Button> {
    let k = width / SIZE.x;
    let (rect, _) = ui.allocate_exact_size(SIZE * k, Sense::hover());
    let at = |x: f32, y: f32| rect.min + vec2(x, y) * k;
    let p = ui.painter().clone();
    let font = |size: f32| FontId::proportional((size * k).max(9.0));
    p.rect_filled(Rect::from_min_max(at(0.0, 64.0), rect.max), 60.0 * k, BODY);
    p.rect_stroke(Rect::from_min_max(at(0.0, 64.0), rect.max), 60.0 * k, Stroke::new(1.5, LINE), egui::StrokeKind::Inside);
    for (x, y, r) in [(140.0, 162.0, 92.0), (860.0, 162.0, 92.0)] {
        p.circle_filled(at(x, y), r * k, BLACK);
        p.circle_stroke(at(x, y), r * k, Stroke::new(1.5, LINE));
    }
    for size in [vec2(84.0, 172.0), vec2(244.0, 56.0)] {
        p.rect_filled(Rect::from_center_size(at(140.0, 372.0), size * k), 10.0 * k, BLACK);
    }
    let screen = Rect::from_min_max(at(306.0, 100.0), at(694.0, 372.0));
    p.rect_filled(screen, 8.0 * k, BLACK);
    p.rect_stroke(screen, 8.0 * k, Stroke::new(1.5, LINE), egui::StrokeKind::Inside);
    let lines = [
        ("Écran tactile", 25.0, WHITE), ("à la souris ou au doigt", 19.0, MUTED), ("", 12.0, MUTED),
        ("Échap : menu", 19.0, WHITE), ("F6 : télé / GamePad", 19.0, WHITE), ("Tab : avance rapide", 19.0, WHITE), ("F12 : capture", 19.0, WHITE),
    ];
    let mut y = 124.0;
    for (text, size, color) in lines {
        p.text(at(500.0, y), Align2::CENTER_CENTER, text, font(size), color);
        y += size + 15.0;
    }
    for (x, y, text) in [(140.0, 274.0, "Stick gauche"), (860.0, 274.0, "Stick droit"), (140.0, 372.0, "Croix")] {
        p.text(at(x, y), Align2::CENTER_CENTER, text, font(16.0), MUTED);
    }
    let mut clicked = None;
    for (b, x, y, name) in PLACES {
        let key = match controls.keys.get(&b).and_then(|keys| keys.first()) {
            _ if waiting == Some(b) => "?",
            Some(key) => short(*key),
            None => "aucune",
        };
        let name = p.layout_no_wrap(name.into(), font(21.0), WHITE);
        let key = p.layout_no_wrap(key.into(), font(20.0), BLACK);
        // Touche blanche comme sur un clavier, avec le nom du bouton à sa gauche
        let cap = vec2(key.size().x.max(20.0 * k) + 16.0 * k, 36.0 * k);
        let gap = if name.size().x > 0.0 { 7.0 * k } else { 0.0 };
        let all = Rect::from_center_size(at(x, y), vec2(name.size().x + gap + cap.x, cap.y));
        let cap = Rect::from_min_size(egui::pos2(all.max.x - cap.x, all.min.y), cap);
        let r = ui.interact(all, ui.scope_id().with(("touche", b as u32)), Sense::click()).on_hover_text(b.wii_u_label());
        p.galley(egui::pos2(all.min.x, all.center().y - name.size().y / 2.0), name, WHITE);
        p.rect_filled(cap, 6.0 * k, WHITE);
        p.galley(cap.center() - key.size() / 2.0, key, BLACK);
        w::focus_ring(ui, &r);
        if r.clicked() {
            clicked = Some(b);
        }
    }
    clicked
}

/// Nom court, qui tient sur une touche dessinée.
fn short(k: Key) -> &'static str {
    match k {
        Key::ArrowUp => "⬆",
        Key::ArrowDown => "⬇",
        Key::ArrowLeft => "⬅",
        Key::ArrowRight => "➡",
        Key::Enter => "Entrée",
        Key::Backspace => "Retour",
        Key::Space => "Espace",
        k => k.name(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_button_is_drawn() {
        for b in Button::WII_U {
            assert_eq!(PLACES.iter().filter(|p| p.0 == b).count(), 1, "{b:?}");
        }
    }
}
