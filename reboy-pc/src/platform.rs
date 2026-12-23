//! Les consoles de ReBoy PC. Les identifiants sont ceux de l'appli Android : les dossiers de
//! sauvegarde ont ainsi la même forme des deux côtés (`saves/gba/Jeu - Profil.sav`).

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Platform {
    Gba,
    Gbc,
    Nds,
    /// Fan games RPG Maker XP, VX et VX Ace. Un « jeu » est un dossier avec son `Game.ini`.
    Rpgm,
}

/// Boutons, avec les numéros de libretro (RETRO_DEVICE_ID_JOYPAD_*).
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, PartialOrd, Ord, Serialize, Deserialize)]
pub enum Button {
    B = 0,
    Y = 1,
    Select = 2,
    Start = 3,
    Up = 4,
    Down = 5,
    Left = 6,
    Right = 7,
    A = 8,
    X = 9,
    L = 10,
    R = 11,
}

impl Button {
    pub const ALL: [Button; 12] = [
        Button::Up, Button::Down, Button::Left, Button::Right, Button::A, Button::B,
        Button::X, Button::Y, Button::L, Button::R, Button::Start, Button::Select,
    ];

    pub fn bit(self) -> u32 {
        1 << self as u32
    }

    pub fn label(self) -> &'static str {
        match self {
            Button::Up => "Haut",
            Button::Down => "Bas",
            Button::Left => "Gauche",
            Button::Right => "Droite",
            Button::A => "A",
            Button::B => "B",
            Button::X => "X",
            Button::Y => "Y",
            Button::L => "L",
            Button::R => "R",
            Button::Start => "Start",
            Button::Select => "Select",
        }
    }
}

impl Platform {
    pub const ALL: [Platform; 4] = [Platform::Gba, Platform::Gbc, Platform::Nds, Platform::Rpgm];

    pub fn id(self) -> &'static str {
        match self {
            Platform::Gba => "gba",
            Platform::Gbc => "gbc",
            Platform::Nds => "nds",
            Platform::Rpgm => "rpgm",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Platform::Gba => "GBA",
            Platform::Gbc => "GBC",
            Platform::Nds => "NDS",
            Platform::Rpgm => "RPG Maker",
        }
    }

    pub fn extensions(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["gba"],
            Platform::Gbc => &["gb", "gbc"],
            Platform::Nds => &["nds"],
            Platform::Rpgm => &[], // reconnus par leur dossier, voir library.rs
        }
    }

    /// Moteurs possibles, du préféré au secours. Le premier présent sur le disque est utilisé.
    pub fn cores(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["mgba"],
            Platform::Gbc => &["sameboy", "gambatte", "mgba"],
            Platform::Nds => &["melondsds", "melonds", "desmume"],
            Platform::Rpgm => &["mkxp-z"],
        }
    }

    /// Taille d'origine de l'image (NDS : les deux écrans l'un au-dessus de l'autre ; RPG Maker : celle de XP, chaque jeu peut la changer).
    pub fn frame_size(self) -> (u32, u32) {
        match self {
            Platform::Gba => (240, 160),
            Platform::Gbc => (160, 144),
            Platform::Nds => (256, 384),
            Platform::Rpgm => (640, 480),
        }
    }

    pub fn dual_screen(self) -> bool {
        self == Platform::Nds
    }

    pub fn from_extension(ext: &str) -> Option<Platform> {
        let ext = ext.to_ascii_lowercase();
        Platform::ALL.into_iter().find(|p| p.extensions().contains(&ext.as_str()))
    }
}
