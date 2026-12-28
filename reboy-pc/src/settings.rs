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

/// Ce que montre l'image d'un jeu Wii U : la télé, l'écran du GamePad, ou les deux.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, Default)]
pub enum WiiUScreen {
    #[default]
    Tv,
    GamePad,
    Inset,
    SideBySide,
    Vertical,
}

impl WiiUScreen {
    pub const ALL: [WiiUScreen; 5] = [WiiUScreen::Tv, WiiUScreen::GamePad, WiiUScreen::Inset, WiiUScreen::SideBySide, WiiUScreen::Vertical];
    pub fn label(self) -> &'static str {
        match self {
            WiiUScreen::Tv => "Télé",
            WiiUScreen::GamePad => "GamePad",
            WiiUScreen::Inset => "GamePad incrusté",
            WiiUScreen::SideBySide => "Côte à côte",
            WiiUScreen::Vertical => "L'un sur l'autre",
        }
    }

    /// Nom pour Cemu.
    pub fn option(self) -> &'static str {
        match self {
            WiiUScreen::Tv => "Default Screen",
            WiiUScreen::GamePad => "GamePad Screen",
            WiiUScreen::Inset => "Picture in Picture",
            WiiUScreen::SideBySide => "Side by Side",
            WiiUScreen::Vertical => "Top Bottom",
        }
    }
}

/// Fond animé de l'accueil, les mêmes que sur le téléphone.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize, Default)]
pub enum Background {
    #[default]
    Cubes,
    Grid,
    Stars,
    Image,
    None,
}

impl Background {
    /// Ceux qui sont livrés avec ReBoy.
    pub const BUILT_IN: [Background; 4] = [Background::Cubes, Background::Grid, Background::Stars, Background::None];
    pub fn label(self) -> &'static str {
        match self {
            Background::Cubes => "Cubes",
            Background::Grid => "Grille",
            Background::Stars => "Étoiles",
            Background::Image => "Mon fond",
            Background::None => "Aucun",
        }
    }
}

#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
pub struct Profile {
    pub name: String,
    /// Numéro du motif en pixels.
    pub avatar: i64,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct ConsoleSettings {
    /// Anciennes versions : un dossier ne servait qu'à une console. Rangé dans `Settings::folders` à la lecture.
    #[serde(skip_serializing)]
    pub folders: Vec<PathBuf>,
    pub filter: Filter,
    pub scale: Scale,
    /// Couleurs proches de l'écran d'origine (GBA / GBC).
    pub color_correction: bool,
    pub frame_blending: bool,
    /// NDS et Wii U : la 3D est calculée en `n` fois la définition d'origine.
    pub resolution: u32,
    pub layout: NdsLayout,
    /// NDS : écrans inversés. Wii U : GamePad de l'autre côté.
    pub swap_screens: bool,
    pub wiiu_screen: WiiUScreen,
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
            wiiu_screen: WiiUScreen::default(),
        }
    }
}

impl ConsoleSettings {
    pub fn for_console(p: Platform) -> ConsoleSettings {
        match p {
            // Déjà en 720p : ni pixels à souligner, ni définition à multiplier sur un PC ordinaire
            Platform::WiiU => ConsoleSettings { filter: Filter::Smooth, resolution: 1, ..Default::default() },
            _ => Default::default(),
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

impl Controls {
    /// Wii U : les flèches sont le stick gauche, et tous les boutons du GamePad ont leur touche.
    pub fn wii_u() -> Controls {
        use Button::*;
        let mut c = Controls::default();
        let keys = [
            (LeftUp, Key::ArrowUp), (LeftDown, Key::ArrowDown), (LeftLeft, Key::ArrowLeft), (LeftRight, Key::ArrowRight),
            (RightUp, Key::I), (RightDown, Key::K), (RightLeft, Key::J), (RightRight, Key::L),
            (Up, Key::T), (Down, Key::G), (Left, Key::F), (Right, Key::H),
            (ZL, Key::E), (ZR, Key::R), (L3, Key::V), (R3, Key::B),
        ];
        c.keys.extend(keys.map(|(b, k)| (b, vec![k])));
        let pad = [(ZL, "LeftTrigger2"), (ZR, "RightTrigger2"), (L3, "LeftThumb"), (R3, "RightThumb")];
        c.pad.extend(pad.map(|(b, n)| (b, n.to_string())));
        c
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
    pub favorite: bool,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Nom du profil : il fait partie du nom des sauvegardes, comme sur le téléphone.
    pub profile: String,
    pub profiles: Vec<Profile>,
    /// Dossiers parcourus : chaque jeu est rangé tout seul dans sa console.
    pub folders: Vec<PathBuf>,
    /// Jeux ajoutés un par un.
    pub files: Vec<PathBuf>,
    pub background: Background,
    /// Fond personnel choisi : image, GIF ou vidéo.
    pub background_image: Option<PathBuf>,
    /// Tous les fonds personnels ajoutés.
    pub wallpapers: Vec<PathBuf>,
    pub show_fps: bool,
    pub muted: bool,
    pub volume: u32,
    pub fast_forward: u32,
    pub fullscreen: bool,
    pub online_covers: bool,
    /// Mode ReboyRemote : l'écran du bas de la NDS est sur le téléphone, le PC garde celui du haut.
    pub phone_screen: bool,
    /// Accepter les jeux que le téléphone diffuse vers ce PC (cast.rs).
    pub receive_cast: bool,
    pub controls: Controls,
    /// Touches de la Wii U, qui a bien plus de boutons.
    pub controls_wiiu: Controls,
    pub consoles: BTreeMap<Platform, ConsoleSettings>,
    /// Clé : chemin du jeu.
    pub games: BTreeMap<String, GameMeta>,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            profile: "Joueur 1".into(),
            profiles: vec![],
            folders: vec![],
            files: vec![],
            background: Background::default(),
            background_image: None,
            wallpapers: vec![],
            show_fps: false,
            muted: false,
            volume: 100,
            fast_forward: 3,
            fullscreen: false,
            online_covers: true,
            phone_screen: true,
            receive_cast: false,
            controls: Controls::default(),
            controls_wiiu: Controls::wii_u(),
            consoles: Platform::ALL.into_iter().map(|p| (p, ConsoleSettings::for_console(p))).collect(),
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
                s.migrate();
                s
            }
            Err(e) => {
                eprintln!("Réglages illisibles : {e}");
                let _ = std::fs::rename(&path, root.join("settings.json.bad"));
                Settings::default()
            }
        }
    }

    fn migrate(&mut self) {
        // Avant la liste des fonds, il n'y en avait qu'un
        if let Some(f) = self.background_image.clone().filter(|f| !self.wallpapers.contains(f)) {
            self.wallpapers.push(f);
        }
        for p in Platform::ALL {
            for dir in std::mem::take(&mut self.console_mut(p).folders) {
                self.add_folder(dir);
            }
        }
    }

    pub fn add_folder(&mut self, dir: PathBuf) {
        if !self.folders.contains(&dir) {
            self.folders.push(dir);
        }
    }

    /// Volume réel, de 0 à 1.
    pub fn gain(&self) -> f32 {
        if self.muted { 0.0 } else { self.volume as f32 / 100.0 }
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
        self.consoles.entry(p).or_insert_with(|| ConsoleSettings::for_console(p))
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
    fn console_folders_become_shared() {
        let mut r: Settings = serde_json::from_str(r#"{"consoles":{"gbc":{"folders":["/a","/b"]},"nds":{"folders":["/b","/c"],"resolution":3}}}"#).unwrap();
        r.migrate();
        assert_eq!(r.folders, ["/a", "/b", "/c"].map(PathBuf::from));
        assert_eq!(r.console(Platform::Nds).resolution, 3);
        // Console ajoutée depuis : ses propres réglages de départ
        assert_eq!(r.console(Platform::WiiU).resolution, 1);
        let again: Settings = serde_json::from_str(&serde_json::to_string(&r).unwrap()).unwrap();
        assert_eq!(again.folders.len(), 3);
        assert!(again.console(Platform::Gbc).folders.is_empty());
    }

    #[test]
    fn single_wallpaper_joins_the_list() {
        let mut r: Settings = serde_json::from_str(r#"{"background":"Image","background_image":"/a.png"}"#).unwrap();
        r.migrate();
        r.migrate();
        assert_eq!(r.wallpapers, [PathBuf::from("/a.png")]);
    }

    #[test]
    fn old_or_partial_file_keeps_defaults() {
        let r: Settings = serde_json::from_str(r#"{"profile":"X"}"#).unwrap();
        assert_eq!(r.volume, 100);
        assert_eq!(r.controls.keys.len(), 12);
        assert_eq!(r.controls_wiiu.keys.len(), Button::WII_U.len());
    }
}
