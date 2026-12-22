//! Clavier et manettes (Xbox, PlayStation, Switch… : tout ce que gilrs reconnaît).

use crate::platform::Button;
use crate::settings::Controls;
use eframe::egui::{self, Key};
use gilrs::{Axis, Button as Pad, EventType, Gilrs};

pub struct Input {
    gilrs: Option<Gilrs>,
    /// Boutons de manette appuyés depuis la dernière image, par nom.
    pub pressed: Vec<String>,
    stick: [bool; 4],
}

const STICK: f32 = 0.5;

impl Input {
    pub fn new() -> Input {
        let gilrs = match Gilrs::new() {
            Ok(g) => Some(g),
            Err(e) => {
                eprintln!("Manettes indisponibles : {e}");
                None
            }
        };
        Input { gilrs, pressed: vec![], stick: [false; 4] }
    }

    pub fn poll(&mut self) {
        self.pressed.clear();
        let Some(g) = &mut self.gilrs else { return };
        while let Some(e) = g.next_event() {
            if let EventType::ButtonPressed(b, _) = e.event {
                if b != Pad::Unknown {
                    self.pressed.push(format!("{b:?}"));
                }
            }
        }
        // Le stick gauche sert aussi de croix, dans les jeux comme dans les menus
        let mut now = [false; 4];
        for (_, p) in g.gamepads() {
            let (x, y) = (p.value(Axis::LeftStickX), p.value(Axis::LeftStickY));
            now = [now[0] || y > STICK, now[1] || y < -STICK, now[2] || x < -STICK, now[3] || x > STICK];
        }
        for (i, name) in ["DPadUp", "DPadDown", "DPadLeft", "DPadRight"].into_iter().enumerate() {
            if now[i] && !self.stick[i] {
                self.pressed.push(name.into());
            }
        }
        self.stick = now;
    }

    pub fn names(&self) -> Vec<String> {
        self.gilrs.iter().flat_map(|g| g.gamepads().map(|(_, p)| p.name().to_string())).collect()
    }

    pub fn was_pressed(&self, name: &str) -> bool {
        self.pressed.iter().any(|p| p == name)
    }

    pub fn is_down(&self, name: &str) -> bool {
        self.gilrs.iter().any(|g| {
            g.gamepads().any(|(_, p)| PADS.iter().any(|b| p.is_pressed(*b) && format!("{b:?}") == name))
        })
    }

    /// Boutons de la console enfoncés, en bits libretro.
    pub fn mask(&self, ctx: &egui::Context, controls: &Controls) -> u32 {
        let mut mask = ctx.input(|i| {
            controls.keys.iter().filter(|(_, keys)| keys.iter().any(|k| i.key_down(*k))).fold(0, |m, (b, _)| m | b.bit())
        });
        for (b, name) in &controls.pad {
            if self.is_down(name) {
                mask |= b.bit();
            }
        }
        for (i, b) in [Button::Up, Button::Down, Button::Left, Button::Right].into_iter().enumerate() {
            if self.stick[i] {
                mask |= b.bit();
            }
        }
        without_opposites(mask)
    }

    /// Ouvre le menu en jeu : bouton central, ou Select + Start.
    pub fn menu_pressed(&self) -> bool {
        self.was_pressed("Mode")
            || (self.was_pressed("Start") && self.is_down("Select"))
            || (self.was_pressed("Select") && self.is_down("Start"))
    }

    /// Traduit la manette en touches pour naviguer dans l'interface.
    pub fn navigation(&self) -> Vec<egui::Event> {
        let map = [
            ("DPadUp", Key::ArrowUp),
            ("DPadDown", Key::ArrowDown),
            ("DPadLeft", Key::ArrowLeft),
            ("DPadRight", Key::ArrowRight),
            ("South", Key::Enter),
        ];
        let mut out = vec![];
        for (name, key) in map {
            if self.was_pressed(name) {
                for pressed in [true, false] {
                    out.push(egui::Event::Key { key, physical_key: None, pressed, repeat: false, modifiers: Default::default() });
                }
            }
        }
        out
    }
}

const PADS: [Pad; 17] = [
    Pad::South, Pad::East, Pad::North, Pad::West, Pad::LeftTrigger, Pad::LeftTrigger2, Pad::RightTrigger, Pad::RightTrigger2,
    Pad::Select, Pad::Start, Pad::Mode, Pad::LeftThumb, Pad::RightThumb, Pad::DPadUp, Pad::DPadDown, Pad::DPadLeft, Pad::DPadRight,
];

/// Une vraie croix ne peut pas donner gauche + droite : certains jeux se bloquent avec les deux.
fn without_opposites(mut m: u32) -> u32 {
    for (a, b) in [(Button::Up, Button::Down), (Button::Left, Button::Right)] {
        let both = a.bit() | b.bit();
        if m & both == both {
            m &= !both;
        }
    }
    m
}

/// Nom d'un bouton de manette pour le joueur (Xbox / PlayStation).
pub fn pad_label(name: &str) -> &str {
    match name {
        "South" => "A / Croix",
        "East" => "B / Rond",
        "North" => "Y / Triangle",
        "West" => "X / Carré",
        "LeftTrigger" => "LB / L1",
        "RightTrigger" => "RB / R1",
        "LeftTrigger2" => "LT / L2",
        "RightTrigger2" => "RT / R2",
        "LeftThumb" => "Stick gauche",
        "RightThumb" => "Stick droit",
        "DPadUp" => "Croix haut",
        "DPadDown" => "Croix bas",
        "DPadLeft" => "Croix gauche",
        "DPadRight" => "Croix droite",
        "Mode" => "Bouton central",
        other => other,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opposite_directions_cancel() {
        let m = Button::Left.bit() | Button::Right.bit() | Button::A.bit();
        assert_eq!(without_opposites(m), Button::A.bit());
        assert_eq!(without_opposites(Button::Up.bit()), Button::Up.bit());
    }

    #[test]
    fn default_pad_names_exist() {
        let names: Vec<String> = PADS.iter().map(|b| format!("{b:?}")).collect();
        for n in Controls::default().pad.values() {
            assert!(names.contains(n), "{n}");
        }
    }
}
