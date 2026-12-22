//! Réglages, gardés dans `<dossier ReBoy>/settings.json`.

use crate::platform::{Button, Platform};
use eframe::egui::Key;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, Default)]
pub enum Filter {
    #[default]
    Sharp,
    Smooth,
    Anime4k,
    Hq,
    Lcd,
    Crt,
}

impl Filter {
    pub const ALL: [Filter; 6] = [Filter::Sharp, Filter::Smooth, Filter::Anime4k, Filter::Hq, Filter::Lcd, Filter::Crt];
    pub fn label(self) -> &'static str {
        match self {
            Filter::Sharp => "Pixels nets",
            Filter::Smooth => "Lissé",
            Filter::Anime4k => "Anime4K",
            Filter::Hq => "Lissage HQ",
            Filter::Lcd => "Écran LCD",
            Filter::Crt => "Télé CRT",
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, Default)]
pub enum Scale {
    #[default]
    Fit,
    Integer,
    Stretch,
}

impl Scale {
    pub const ALL: [Scale; 3] = [Scale::Fit, Scale::Integer, Scale::Stretch];
    pub fn label(self) -> &'static str {
        match self {
            Scale::Fit => "Adapter",
            Scale::Integer => "Pixels entiers",
            Scale::Stretch => "Étirer",
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, Default)]
pub enum NdsLayout {
    #[default]
    LargeSmall,
    Vertical,
    SideBySide,
    TopFocus,
}

impl NdsLayout {
    pub const ALL: [NdsLayout; 4] = [NdsLayout::LargeSmall, NdsLayout::Vertical, NdsLayout::SideBySide, NdsLayout::TopFocus];
    pub fn label(self) -> &'static str {
        match self {
            NdsLayout::LargeSmall => "Grand + petit",
            NdsLayout::Vertical => "L'un sur l'autre",
            NdsLayout::SideBySide => "Côte à côte",
            NdsLayout::TopFocus => "Petit incrusté",
        }
    }
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct ConsoleSettings {
    pub folders: Vec<PathBuf>,
    pub filter: Filter,
    pub scale: Scale,
    /// Couleurs proches de l'écran d'origine (GBA / GBC).
    pub color_correction: bool,
    pub frame_blending: bool,
    /// NDS : la 3D est calculée en `n` fois la définition d'origine.
    pub resolution: u32,
    pub layout: NdsLayout,
    pub swap_screens: bool,
}

impl Default for ConsoleSettings {
    fn default() -> Self {
        ConsoleSettings {
            folders: vec![],
            filter: Filter::default(),
            scale: Scale::default(),
            color_correction: true,
            frame_blending: false,
            resolution: 4,
            layout: NdsLayout::default(),
            swap_screens: false,
        }
    }
}

/// Touches du clavier (plusieurs possibles par bouton) et boutons de manette.
#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Controls {
    #[serde(with = "key_map")]
    pub keys: BTreeMap<Button, Vec<Key>>,
    pub pad: BTreeMap<Button, String>,
}

impl Default for Controls {
    fn default() -> Self {
        use Button::*;
        // Mêmes touches que le mode ReBoy Remote ; Z/W et A/Q pour marcher en QWERTY comme en AZERTY.
        let keys = [
            (Up, vec![Key::ArrowUp]),
            (Down, vec![Key::ArrowDown]),
            (Left, vec![Key::ArrowLeft]),
            (Right, vec![Key::ArrowRight]),
            (A, vec![Key::X]),
            (B, vec![Key::Z, Key::W]),
            (X, vec![Key::S]),
            (Y, vec![Key::A, Key::Q]),
            (L, vec![Key::D]),
            (R, vec![Key::C]),
            (Start, vec![Key::Enter]),
            (Select, vec![Key::Backspace]),
        ];
        // Par position, comme sur une vraie console : A = bouton de droite, B = bouton du bas.
        let pad = [
            (Up, "DPadUp"),
            (Down, "DPadDown"),
            (Left, "DPadLeft"),
            (Right, "DPadRight"),
            (A, "East"),
            (B, "South"),
            (X, "North"),
            (Y, "West"),
            (L, "LeftTrigger"),
            (R, "RightTrigger"),
            (Start, "Start"),
            (Select, "Select"),
        ];
        Controls {
            keys: keys.into_iter().collect(),
            pad: pad.into_iter().map(|(b, n)| (b, n.to_string())).collect(),
        }
    }
}

/// egui::Key s'écrit par son nom, pour que le fichier reste lisible et stable.
mod key_map {
    use super::*;
    use serde::{Deserializer, Serializer};

    pub fn serialize<S: Serializer>(map: &BTreeMap<Button, Vec<Key>>, s: S) -> Result<S::Ok, S::Error> {
        map.iter().map(|(b, k)| (*b, k.iter().map(|k| k.name()).collect::<Vec<_>>())).collect::<BTreeMap<_, _>>().serialize(s)
    }

    pub fn deserialize<'de, D: Deserializer<'de>>(d: D) -> Result<BTreeMap<Button, Vec<Key>>, D::Error> {
        let names = BTreeMap::<Button, Vec<String>>::deserialize(d)?;
        Ok(names.into_iter().map(|(b, v)| (b, v.iter().filter_map(|n| Key::from_name(n)).collect())).collect())
    }
}

#[derive(Clone, Copy, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct GameMeta {
    /// Secondes depuis 1970 ; 0 = jamais lancé.
    pub last_played: u64,
    pub play_seconds: u64,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Nom du profil : il fait partie du nom des sauvegardes, comme sur le téléphone.
    pub profile: String,
    pub volume: u32,
    pub fast_forward: u32,
    pub fullscreen: bool,
    pub online_covers: bool,
    /// Mode ReboyRemote : l'écran du bas de la NDS est sur le téléphone, le PC garde celui du haut.
    pub phone_screen: bool,
    pub controls: Controls,
    pub consoles: BTreeMap<Platform, ConsoleSettings>,
    /// Clé : chemin du jeu.
    pub games: BTreeMap<String, GameMeta>,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            profile: "Joueur 1".into(),
            volume: 100,
            fast_forward: 3,
            fullscreen: false,
            online_covers: true,
            phone_screen: true,
            controls: Controls::default(),
            consoles: Platform::ALL.into_iter().map(|p| (p, ConsoleSettings::default())).collect(),
            games: BTreeMap::new(),
        }
    }
}

impl Settings {
    /// Un fichier illisible est mis de côté (`.bad`) plutôt qu'écrasé.
    pub fn load(root: &Path) -> Settings {
        let path = root.join("settings.json");
        let Ok(text) = std::fs::read_to_string(&path) else { return Settings::default() };
        match serde_json::from_str::<Settings>(&text) {
            Ok(mut s) => {
                for p in Platform::ALL {
                    s.consoles.entry(p).or_default();
                }
                s
            }
            Err(e) => {
                eprintln!("Réglages illisibles : {e}");
                let _ = std::fs::rename(&path, root.join("settings.json.bad"));
                Settings::default()
            }
        }
    }

    pub fn save(&self, root: &Path) {
        let text = serde_json::to_string_pretty(self).expect("réglages");
        if let Err(e) = crate::saves::write_atomic(&root.join("settings.json"), text.as_bytes()) {
            eprintln!("Réglages non enregistrés : {e}");
        }
    }

    pub fn console(&self, p: Platform) -> &ConsoleSettings {
        &self.consoles[&p]
    }

    pub fn console_mut(&mut self, p: Platform) -> &mut ConsoleSettings {
        self.consoles.entry(p).or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        let mut s = Settings { profile: "Gabriel".into(), ..Default::default() };
        s.console_mut(Platform::Nds).resolution = 6;
        let t = serde_json::to_string(&s).unwrap();
        let r: Settings = serde_json::from_str(&t).unwrap();
        assert_eq!(r.profile, "Gabriel");
        assert_eq!(r.console(Platform::Nds).resolution, 6);
        assert_eq!(r.controls.keys, s.controls.keys);
    }

    #[test]
    fn old_or_partial_file_keeps_defaults() {
        let r: Settings = serde_json::from_str(r#"{"profile":"X"}"#).unwrap();
        assert_eq!(r.volume, 100);
        assert_eq!(r.controls.keys.len(), 12);
    }
}
