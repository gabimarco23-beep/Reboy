//! Clavier et manettes (Xbox, PlayStation, Switch… : tout ce que gilrs reconnaît).

use crate::platform::Button;
use crate::settings::Controls;
use eframe::egui::{self, Key};
use gilrs::{Axis, Button as Pad, EventType, Gilrs};
use std::time::{Duration, Instant};

pub struct Input {
    gilrs: Option<Gilrs>,
    /// Boutons de manette appuyés depuis la dernière image, par nom.
    pub pressed: Vec<String>,
    stick: [bool; 4],
    /// Le téléphone en mode ReboyRemote : boutons enfoncés, et boutons appuyés à l'instant.
    phone: u32,
    phone_pressed: Vec<&'static str>,
    phone_hold: Option<(Button, Instant)>,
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
        Input { gilrs, pressed: vec![], stick: [false; 4], phone: 0, phone_pressed: vec![], phone_hold: None }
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

    /// Touches venues du téléphone. Dans les menus, A valide, B revient, et la croix gardée appuyée se répète.
    pub fn set_phone(&mut self, mask: u32, pressed: u32) {
        self.phone = mask;
        self.phone_pressed.clear();
        for (b, name) in PHONE_MENU {
            if pressed & b.bit() != 0 {
                self.phone_pressed.push(name);
                if name.starts_with("DPad") {
                    self.phone_hold = Some((b, Instant::now() + Duration::from_millis(400)));
                }
            }
        }
        if let Some((b, next)) = self.phone_hold {
            if mask & b.bit() == 0 {
                self.phone_hold = None;
            } else if Instant::now() >= next {
                self.phone_hold = Some((b, Instant::now() + Duration::from_millis(110)));
                self.phone_pressed.extend(PHONE_MENU.iter().find(|(x, _)| *x == b).map(|(_, n)| *n));
            }
        }
    }

    pub fn names(&self) -> Vec<String> {
        self.gilrs.iter().flat_map(|g| g.gamepads().map(|(_, p)| p.name().to_string())).collect()
    }

    pub fn was_pressed(&self, name: &str) -> bool {
        self.pressed.iter().any(|p| p == name) || self.phone_pressed.contains(&name)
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
        without_opposites(mask | self.phone)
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

/// Dans les menus : noms des boutons de manette équivalents.
const PHONE_MENU: [(Button, &str); 12] = [
    (Button::Up, "DPadUp"),
    (Button::Down, "DPadDown"),
    (Button::Left, "DPadLeft"),
    (Button::Right, "DPadRight"),
    (Button::A, "South"),
    (Button::B, "East"),
    (Button::X, "West"),
    (Button::Y, "North"),
    (Button::L, "LeftTrigger"),
    (Button::R, "RightTrigger"),
    (Button::Start, "Start"),
    (Button::Select, "Select"),
];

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
    fn phone_moves_in_menus() {
        let mut i = Input { gilrs: None, pressed: vec![], stick: [false; 4], phone: 0, phone_pressed: vec![], phone_hold: None };
        i.set_phone(Button::Down.bit(), Button::Down.bit());
        assert!(i.was_pressed("DPadDown"));
        i.set_phone(Button::Down.bit(), 0);
        assert!(!i.was_pressed("DPadDown"), "pas de répétition immédiate");
        i.phone_hold = Some((Button::Down, Instant::now()));
        i.set_phone(Button::Down.bit(), 0);
        assert!(i.was_pressed("DPadDown"), "répétition si la touche reste appuyée");
        i.set_phone(Button::A.bit(), Button::A.bit());
        assert!(i.was_pressed("South") && i.phone_hold.is_none());
    }

    #[test]
    fn default_pad_names_exist() {
        let names: Vec<String> = PADS.iter().map(|b| format!("{b:?}")).collect();
        for n in Controls::default().pad.values() {
            assert!(names.contains(n), "{n}");
        }
    }
}
