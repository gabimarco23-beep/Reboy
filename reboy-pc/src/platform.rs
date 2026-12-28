//! Les consoles de ReBoy PC. Les identifiants sont ceux de l'appli Android : les dossiers de
//! sauvegarde ont ainsi la même forme des deux côtés (`saves/gba/Jeu - Profil.sav`).

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Platform {
    Gba,
    Gbc,
    Nds,
    #[serde(rename = "3ds")]
    N3ds,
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
    // Seulement sur 3DS. Les bits 14 et 15 sont les clics des sticks chez libretro.
    Zl = 12,
    Zr = 13,
    // Stick C au clavier : pas des boutons pour le moteur, voir Input::n3ds
    CUp = 16,
    CDown = 17,
    CLeft = 18,
    CRight = 19,
}

impl Button {
    pub const ALL: [Button; 12] = [
        Button::Up, Button::Down, Button::Left, Button::Right, Button::A, Button::B,
        Button::X, Button::Y, Button::L, Button::R, Button::Start, Button::Select,
    ];
    pub const N3DS_ONLY: [Button; 6] = [Button::Zl, Button::Zr, Button::CUp, Button::CDown, Button::CLeft, Button::CRight];
    /// Bits des boutons communs à toutes les consoles.
    pub const COMMON: u32 = 0xfff;
    /// Avec ZL et ZR.
    pub const N3DS: u32 = 0x3fff;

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
            Button::Zl => "ZL",
            Button::Zr => "ZR",
            Button::CUp => "Stick C haut",
            Button::CDown => "Stick C bas",
            Button::CLeft => "Stick C gauche",
            Button::CRight => "Stick C droite",
        }
    }
}

impl Platform {
    pub const ALL: [Platform; 5] = [Platform::Gba, Platform::Gbc, Platform::Nds, Platform::N3ds, Platform::Rpgm];

    pub fn id(self) -> &'static str {
        match self {
            Platform::Gba => "gba",
            Platform::Gbc => "gbc",
            Platform::Nds => "nds",
            Platform::N3ds => "3ds",
            Platform::Rpgm => "rpgm",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Platform::Gba => "GBA",
            Platform::Gbc => "GBC",
            Platform::Nds => "NDS",
            Platform::N3ds => "3DS",
            Platform::Rpgm => "RPG Maker",
        }
    }

    pub fn extensions(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["gba"],
            Platform::Gbc => &["gb", "gbc"],
            Platform::Nds => &["nds"],
            // « app » (Android) n'y est pas : ce serait chaque élément d'un dossier « sdmc »
            Platform::N3ds => &["3ds", "cci", "cxi", "3dsx", "z3ds", "z3dsx", "zcci", "zcxi"],
            Platform::Rpgm => &[], // reconnus par leur dossier, voir library.rs
        }
    }

    /// Moteurs possibles, du préféré au secours. Le premier présent sur le disque est utilisé.
    pub fn cores(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["mgba"],
            Platform::Gbc => &["sameboy", "gambatte", "mgba"],
            Platform::Nds => &["melondsds", "melonds", "desmume"],
            Platform::N3ds => &["azahar"],
            Platform::Rpgm => &["mkxp-z"],
        }
    }

    /// Taille d'origine de l'image (NDS et 3DS : les deux écrans l'un au-dessus de l'autre ; RPG Maker : celle de XP, chaque jeu peut la changer).
    pub fn frame_size(self) -> (u32, u32) {
        match self {
            Platform::Gba => (240, 160),
            Platform::Gbc => (160, 144),
            Platform::Nds => (256, 384),
            Platform::N3ds => (400, 480),
            Platform::Rpgm => (640, 480),
        }
    }

    pub fn dual_screen(self) -> bool {
        matches!(self, Platform::Nds | Platform::N3ds)
    }

    /// Zone de l'écran du bas dans l'image, de 0 à 1 : gauche, haut, largeur, hauteur.
    /// Celui de la 3DS (320 × 240) est centré sous celui du haut (400 × 240).
    pub fn bottom_screen(self) -> [f32; 4] {
        if self == Platform::N3ds { [0.1, 0.5, 0.8, 0.5] } else { [0.0, 0.5, 1.0, 0.5] }
    }

    pub fn from_extension(ext: &str) -> Option<Platform> {
        let ext = ext.to_ascii_lowercase();
        Platform::ALL.into_iter().find(|p| p.extensions().contains(&ext.as_str()))
    }
}
