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
    /// Wii U : image disque, archive `.wua` ou dossier de jeu avec son `code/*.rpx`.
    WiiU,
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
    // La suite n'existe que sur Wii U
    ZL = 12,
    ZR = 13,
    /// Clics des sticks.
    L3 = 14,
    R3 = 15,
    // Sens des sticks au clavier : des numéros à nous, que le moteur ne voit pas
    LeftUp = 16,
    LeftDown = 17,
    LeftLeft = 18,
    LeftRight = 19,
    RightUp = 20,
    RightDown = 21,
    RightLeft = 22,
    RightRight = 23,
}

impl Button {
    pub const ALL: [Button; 12] = [
        Button::Up, Button::Down, Button::Left, Button::Right, Button::A, Button::B,
        Button::X, Button::Y, Button::L, Button::R, Button::Start, Button::Select,
    ];

    /// Tous ceux du GamePad de la Wii U.
    pub const WII_U: [Button; 24] = [
        Button::LeftUp, Button::LeftDown, Button::LeftLeft, Button::LeftRight, Button::L3,
        Button::RightUp, Button::RightDown, Button::RightLeft, Button::RightRight, Button::R3,
        Button::Up, Button::Down, Button::Left, Button::Right, Button::A, Button::B, Button::X, Button::Y,
        Button::L, Button::R, Button::ZL, Button::ZR, Button::Start, Button::Select,
    ];

    pub fn bit(self) -> u32 {
        1 << self as u32
    }

    /// Nom sur le GamePad de la Wii U.
    pub fn wii_u_label(self) -> &'static str {
        match self {
            Button::Up => "Croix haut",
            Button::Down => "Croix bas",
            Button::Left => "Croix gauche",
            Button::Right => "Croix droite",
            Button::Start => "+ (Start)",
            Button::Select => "− (Select)",
            b => b.label(),
        }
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
            Button::ZL => "ZL",
            Button::ZR => "ZR",
            Button::L3 => "Clic du stick gauche",
            Button::R3 => "Clic du stick droit",
            Button::LeftUp => "Stick gauche, haut",
            Button::LeftDown => "Stick gauche, bas",
            Button::LeftLeft => "Stick gauche, gauche",
            Button::LeftRight => "Stick gauche, droite",
            Button::RightUp => "Stick droit, haut",
            Button::RightDown => "Stick droit, bas",
            Button::RightLeft => "Stick droit, gauche",
            Button::RightRight => "Stick droit, droite",
        }
    }
}

impl Platform {
    pub const ALL: [Platform; 5] = [Platform::Gba, Platform::Gbc, Platform::Nds, Platform::Rpgm, Platform::WiiU];

    pub fn id(self) -> &'static str {
        match self {
            Platform::Gba => "gba",
            Platform::Gbc => "gbc",
            Platform::Nds => "nds",
            Platform::Rpgm => "rpgm",
            Platform::WiiU => "wiiu",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Platform::Gba => "GBA",
            Platform::Gbc => "GBC",
            Platform::Nds => "NDS",
            Platform::Rpgm => "RPG Maker",
            Platform::WiiU => "Wii U",
        }
    }

    pub fn extensions(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["gba"],
            Platform::Gbc => &["gb", "gbc"],
            Platform::Nds => &["nds"],
            Platform::Rpgm => &[], // reconnus par leur dossier, voir library.rs
            Platform::WiiU => &["wua", "wux", "wud", "rpx"],
        }
    }

    /// Moteurs possibles, du préféré au secours. Le premier présent sur le disque est utilisé.
    pub fn cores(self) -> &'static [&'static str] {
        match self {
            Platform::Gba => &["mgba"],
            Platform::Gbc => &["sameboy", "gambatte", "mgba"],
            Platform::Nds => &["melondsds", "melonds", "desmume"],
            Platform::Rpgm => &["mkxp-z"],
            Platform::WiiU => &["cemu"],
        }
    }

    /// Taille d'origine de l'image (NDS : les deux écrans l'un au-dessus de l'autre ; RPG Maker : celle de XP, chaque jeu peut la changer ; Wii U : la télé).
    pub fn frame_size(self) -> (u32, u32) {
        match self {
            Platform::Gba => (240, 160),
            Platform::Gbc => (160, 144),
            Platform::Nds => (256, 384),
            Platform::Rpgm => (640, 480),
            Platform::WiiU => (1280, 720),
        }
    }

    pub fn dual_screen(self) -> bool {
        self == Platform::Nds
    }

    /// Le moteur ouvre le jeu là où il est (dossier, ou fichier de plusieurs Go), et ses messages sont montrés.
    pub fn in_place(self) -> bool {
        matches!(self, Platform::Rpgm | Platform::WiiU)
    }

    /// Le moteur choisit la taille de son image, qui peut changer en jouant.
    pub fn own_size(self) -> bool {
        matches!(self, Platform::Rpgm | Platform::WiiU)
    }

    /// La Wii U a trop de mémoire vive : Cemu ne sait pas l'enregistrer.
    pub fn quick_saves(self) -> bool {
        self != Platform::WiiU
    }

    pub fn from_extension(ext: &str) -> Option<Platform> {
        let ext = ext.to_ascii_lowercase();
        Platform::ALL.into_iter().find(|p| p.extensions().contains(&ext.as_str()))
    }
}
