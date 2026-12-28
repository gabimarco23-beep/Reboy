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
    /// Sticks gauche et droit, de -1 à 1, vers la droite et vers le bas.
    sticks: [(f32, f32); 2],
    /// Le téléphone en mode ReboyRemote : boutons enfoncés, et boutons appuyés à l'instant.
    phone: u32,
    phone_pressed: Vec<&'static str>,
    phone_hold: Option<(Button, Instant)>,
    /// Touches déjà enfoncées quand le clavier change de rôle : ignorées jusqu'à ce qu'on les relâche.
    stale: Vec<Key>,
    typing: bool,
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
        Input { gilrs, pressed: vec![], stick: [false; 4], sticks: [(0.0, 0.0); 2], phone: 0, phone_pressed: vec![], phone_hold: None, stale: vec![], typing: false }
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
        self.sticks = [(0.0, 0.0); 2];
        for (_, p) in g.gamepads() {
            let (x, y) = (p.value(Axis::LeftStickX), p.value(Axis::LeftStickY));
            self.sticks[0] = furthest(self.sticks[0], (x, -y));
            self.sticks[1] = furthest(self.sticks[1], (p.value(Axis::RightStickX), -p.value(Axis::RightStickY)));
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
        let keyboard = ctx.input(|i| {
            controls.keys.iter().filter(|(_, keys)| keys.iter().any(|k| i.key_down(*k))).fold(0, |m, (b, _)| m | b.bit())
        });
        without_opposites(keyboard | self.pads(controls))
    }

    /// Manettes et téléphone, sans le clavier.
    fn pads(&self, controls: &Controls) -> u32 {
        let mut mask = 0;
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
        // Les autres boutons du téléphone n'existent que sur Wii U
        mask | self.phone & 0xfff
    }

    /// Jeux RPG Maker, prévus pour le clavier : boutons enfoncés, et touches à donner telles quelles.
    /// Entrée et Espace valident, Maj et Ctrl sont ceux du jeu. Quand il attend du texte (`typing`), tout
    /// le clavier est pour lui.
    pub fn rpg_maker(&mut self, ctx: &egui::Context, controls: &Controls, typing: bool) -> (u32, Vec<u32>) {
        let (down, shift, ctrl) = ctx.input(|i| (i.keys_down.iter().copied().collect::<Vec<Key>>(), i.modifiers.shift, i.modifiers.ctrl));
        if typing != self.typing {
            self.typing = typing;
            self.stale = down.clone();
        }
        self.stale.retain(|k| down.contains(k));
        let (mut mask, codes) = rpg_maker_keys(down.into_iter().filter(|k| !self.stale.contains(k)), shift, ctrl, controls, typing);
        for (stick, bit) in [("LeftThumb", GAME_Y), ("RightThumb", GAME_Z)] {
            if self.is_down(stick) {
                mask |= bit;
            }
        }
        (without_opposites(mask | self.pads(controls)), codes)
    }

    /// Wii U : boutons (numéros libretro) et sticks. Quand le jeu attend du texte (`typing`), le clavier
    /// n'est plus une manette.
    pub fn wii_u(&mut self, ctx: &egui::Context, controls: &Controls, typing: bool) -> (u32, [(f32, f32); 2]) {
        let down = ctx.input(|i| i.keys_down.iter().copied().collect::<Vec<Key>>());
        if typing != self.typing {
            self.typing = typing;
            self.stale = down.clone();
        }
        self.stale.retain(|k| down.contains(k));
        let pad = controls.pad.iter().filter(|(_, name)| self.is_down(name)).fold(0, |m, (b, _)| m | b.bit());
        let keys = if typing { 0 } else { wii_u_keys(&down, &self.stale, controls) };
        let mask = without_opposites((pad | keys | self.phone) & 0xffff);
        (mask, [furthest(self.sticks[0], direction(keys >> Button::LeftUp as u32)), furthest(self.sticks[1], direction(keys >> Button::RightUp as u32))])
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

/// La position la plus éloignée du centre.
fn furthest(a: (f32, f32), b: (f32, f32)) -> (f32, f32) {
    if a.0.hypot(a.1) >= b.0.hypot(b.1) { a } else { b }
}

/// Stick poussé à fond : un bit par sens, dans l'ordre haut, bas, gauche, droite.
fn direction(bits: u32) -> (f32, f32) {
    let on = |i: u32| (bits >> i & 1) as f32;
    let (x, y) = (on(3) - on(2), on(1) - on(0));
    let k = x.hypot(y).max(1.0);
    (x / k, y / k)
}

fn wii_u_keys(down: &[Key], stale: &[Key], controls: &Controls) -> u32 {
    let held = |k: &Key| down.contains(k) && !stale.contains(k);
    controls.keys.iter().filter(|(_, keys)| keys.iter().any(held)).fold(0, |m, (b, _)| m | b.bit())
}

/// Boutons Y et Z de RPG Maker, que les consoles n'ont pas : clics des deux sticks pour le moteur.
const GAME_Y: u32 = 1 << 14;
const GAME_Z: u32 = 1 << 15;

/// Touches de RPG Maker, celles que les jeux annoncent (« X : Quitter », « S : lancer une Ball »), tant que
/// le joueur n'a pas changé leur rôle dans ReBoy. Le bouton A de RPG Maker est le X des consoles, son X leur Y,
/// et C, qui valide, leur A.
fn original_key(k: Key, controls: &Controls) -> Option<u32> {
    let (button, bit) = match k {
        Key::Z => (Button::B, Button::X.bit()),
        Key::X => (Button::A, Button::B.bit()),
        Key::C => (Button::R, Button::A.bit()),
        Key::A => (Button::Y, Button::Y.bit()),
        Key::S => (Button::X, GAME_Y),
        Key::D => (Button::L, GAME_Z),
        Key::Q => (Button::Y, Button::L.bit()),
        Key::W => (Button::B, Button::R.bit()),
        _ => return None,
    };
    controls.keys.get(&button).is_some_and(|keys| keys.contains(&k)).then_some(bit)
}

fn rpg_maker_keys(down: impl Iterator<Item = Key>, shift: bool, ctrl: bool, controls: &Controls, typing: bool) -> (u32, Vec<u32>) {
    let mut mask = 0;
    let mut codes = vec![];
    for k in down {
        let button = match k {
            // Certains jeux lisent ces touches comme des boutons, même pendant la saisie
            _ if typing => {
                codes.extend(retro_key(k));
                match k {
                    Key::Enter => Some(Button::A),
                    Key::ArrowUp => Some(Button::Up),
                    Key::ArrowDown => Some(Button::Down),
                    Key::ArrowLeft => Some(Button::Left),
                    Key::ArrowRight => Some(Button::Right),
                    _ => continue,
                }
            }
            Key::Enter | Key::Space => Some(Button::A),
            _ if original_key(k, controls).is_some() => {
                mask |= original_key(k, controls).unwrap_or(0);
                continue;
            }
            _ => controls.keys.iter().find(|(_, keys)| keys.contains(&k)).map(|(b, _)| *b),
        };
        match button {
            Some(b) => mask |= b.bit(),
            None => codes.extend(retro_key(k)),
        }
    }
    // Sur beaucoup de claviers les chiffres se tapent avec Maj : le jeu lirait « ! » au lieu de « 1 »
    let digit = codes.iter().any(|c| (48..58).contains(c));
    // Gâchettes R2 et L2 : Maj et Ctrl du jeu. Dans RPG Maker, Maj est aussi son bouton A (courir…).
    for (on, code, bits) in [(shift && !(typing && digit), 304, 1 << 13 | Button::X.bit()), (ctrl, 306, 1 << 12)] {
        if on {
            codes.push(code);
            mask |= if typing { 0 } else { bits };
        }
    }
    (mask, codes)
}

/// Code RETROK d'une touche, sauf celles dont ReBoy se sert pendant le jeu.
fn retro_key(k: Key) -> Option<u32> {
    use Key::*;
    const LETTERS: [Key; 26] = [A, B, C, D, E, F, G, H, I, J, K, L, M, N, O, P, Q, R, S, T, U, V, W, X, Y, Z];
    const DIGITS: [Key; 10] = [Num0, Num1, Num2, Num3, Num4, Num5, Num6, Num7, Num8, Num9];
    let place = |list: &[Key]| list.iter().position(|x| *x == k).map(|i| i as u32);
    if let Some(i) = place(&LETTERS) {
        return Some(97 + i);
    }
    if let Some(i) = place(&DIGITS) {
        return Some(48 + i);
    }
    Some(match k {
        F1 => 282,
        F2 => 283,
        F3 => 284,
        F4 => 285,
        F6 => 287,
        F7 => 288,
        F9 => 290,
        F10 => 291,
        Backspace => 8,
        Enter => 13,
        Space => 32,
        Quote => 39,
        Comma => 44,
        Minus => 45,
        Period => 46,
        Slash => 47,
        Semicolon => 59,
        Equals => 61,
        Delete => 127,
        ArrowUp => 273,
        ArrowDown => 274,
        ArrowRight => 275,
        ArrowLeft => 276,
        Insert => 277,
        Home => 278,
        End => 279,
        PageUp => 280,
        PageDown => 281,
        // Échap, Tab, F5, F8, F11 et F12 sont à ReBoy
        _ => return None,
    })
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
    fn rpg_maker_keyboard() {
        let c = Controls::default();
        let keys = |k: &[Key], shift, typing| rpg_maker_keys(k.iter().copied(), shift, false, &c, typing);
        assert_eq!(keys(&[Key::Enter], false, false), (Button::A.bit(), vec![]));
        assert_eq!(keys(&[Key::X, Key::F, Key::F5], true, false), (Button::B.bit() | Button::X.bit() | 1 << 13, vec![102, 304]));
        assert_eq!(keys(&[Key::C], false, false), (Button::A.bit(), vec![]));
        assert_eq!(keys(&[Key::S], false, false), (GAME_Y, vec![]));
        assert_eq!(keys(&[Key::D, Key::Q, Key::A], false, false), (GAME_Z | Button::L.bit() | Button::Y.bit(), vec![]));
        assert_eq!(keys(&[Key::S], false, true), (0, vec![115]));
        let mut own = Controls::default();
        own.keys.insert(Button::X, vec![Key::F]);
        own.keys.insert(Button::R, vec![Key::S]);
        assert_eq!(rpg_maker_keys([Key::S].into_iter(), false, false, &own, false), (Button::R.bit(), vec![]));
        assert_eq!(keys(&[Key::X], true, true), (0, vec![120, 304]));
        assert_eq!(keys(&[Key::Num1, Key::Enter], true, true), (Button::A.bit(), vec![49, 13]));
    }

    #[test]
    fn wii_u_keyboard() {
        let c = Controls::wii_u();
        // Chaque bouton du GamePad a sa touche, et aucune ne sert deux fois
        assert!(Button::WII_U.iter().all(|b| c.keys.get(b).is_some_and(|k| !k.is_empty())));
        let all: Vec<Key> = c.keys.values().flatten().copied().collect();
        assert!(all.iter().all(|k| all.iter().filter(|x| *x == k).count() == 1));
        let m = wii_u_keys(&[Key::X, Key::ArrowUp, Key::E, Key::J], &[], &c);
        assert_eq!(m, Button::A.bit() | Button::LeftUp.bit() | Button::ZL.bit() | Button::RightLeft.bit());
        assert_eq!(direction(m >> Button::LeftUp as u32 & 15), (0.0, -1.0));
        assert_eq!(direction(m >> Button::RightUp as u32), (-1.0, 0.0));
        assert_eq!(wii_u_keys(&[Key::Enter], &[Key::Enter], &c), 0, "la touche qui a validé le texte n'est pas un bouton");
        assert_eq!(direction(0b1100), (0.0, 0.0));
        let (x, y) = direction(0b1010);
        assert!(x > 0.7 && y > 0.7 && x.hypot(y) < 1.001);
        assert_eq!(furthest((0.1, 0.0), (0.0, -1.0)), (0.0, -1.0));
    }

    #[test]
    fn phone_moves_in_menus() {
        let mut i = Input { gilrs: None, pressed: vec![], stick: [false; 4], sticks: [(0.0, 0.0); 2], phone: 0, phone_pressed: vec![], phone_hold: None, stale: vec![], typing: false };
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
        for n in Controls::default().pad.values().chain(Controls::wii_u().pad.values()) {
            assert!(names.contains(n), "{n}");
        }
    }
}
