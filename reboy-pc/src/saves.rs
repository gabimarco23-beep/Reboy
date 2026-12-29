//! Dossier ReBoy de l'ordinateur, rangé comme celui du téléphone :
//!
//! - saves/<console>/« Jeu - Profil.sav » : la sauvegarde de la cartouche
//! - saves/rpgm/« Jeu - Profil »/ : les fichiers de sauvegarde d'un jeu RPG Maker
//! - saves/3ds/Azahar/sdmc/ : la carte SD de la 3DS, voir n3ds.rs
//! - saves/wiiu/« Profil »/ : la mémoire de la Wii U de ce profil, avec les sauvegardes de tous ses jeux
//! - states/<console>/« Jeu - Profil.stateN » : les sauvegardes rapides et leur aperçu .png
//! - screenshots/, covers/

use crate::library::Game;
use crate::platform::Platform;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::SystemTime;

/// `REBOY_HOME`, sinon « ReBoy » dans le dossier de l'utilisateur.
pub fn root() -> PathBuf {
    if let Some(p) = std::env::var_os("REBOY_HOME") {
        return p.into();
    }
    let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" });
    home.map(PathBuf::from).unwrap_or_else(|| ".".into()).join("ReBoy")
}

/// Même règle que `safeFileName` sur Android : les deux applis doivent donner le même nom.
pub fn safe_file_name(s: &str) -> String {
    let t: String = s.chars().map(|c| if "\\/:*?\"<>|".contains(c) { '_' } else { c }).collect();
    let t = t.trim();
    if t.is_empty() { "ReBoy".into() } else { t.chars().take(120).collect() }
}

/// Écrit à côté puis remplace : une coupure ne laisse jamais une sauvegarde à moitié écrite.
pub fn write_atomic(path: &Path, data: &[u8]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let mut tmp = path.as_os_str().to_owned();
    tmp.push(".tmp");
    let tmp = PathBuf::from(tmp);
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(data)?;
        f.sync_all()?;
    }
    std::fs::rename(&tmp, path)
}

#[derive(Clone)]
pub struct SavePaths {
    pub base: String,
    pub save_dir: PathBuf,
    pub state_dir: PathBuf,
    game_dir: PathBuf,
    platform: Platform,
    /// 3DS : dossier de la sauvegarde, s'il est connu.
    title_dir: Option<PathBuf>,
}

impl SavePaths {
    pub fn new(root: &Path, game: &Game, profile: &str) -> SavePaths {
        let base = safe_file_name(&format!("{} - {}", game.title, profile));
        let save_dir = root.join("saves").join(game.platform.id());
        SavePaths {
            game_dir: save_dir.join(if game.platform == Platform::WiiU { safe_file_name(profile) } else { base.clone() }),
            platform: game.platform,
            base,
            save_dir,
            state_dir: root.join("states").join(game.platform.id()),
            title_dir: if game.platform == Platform::N3ds { crate::n3ds::save_dir(root, &game.path) } else { None },
        }
    }

    pub fn title_dir(&self) -> Option<&Path> {
        self.title_dir.as_deref()
    }

    pub fn sav(&self) -> PathBuf {
        self.save_dir.join(format!("{}.sav", self.base))
    }

    /// RPG Maker : le jeu écrit lui-même ses fichiers, dans un dossier par profil. Wii U : une console par profil.
    pub fn game_dir(&self) -> PathBuf {
        self.game_dir.clone()
    }

    /// Date de la sauvegarde, s'il y en a une. Inconnue pour la Wii U, qui range les jeux par numéro.
    pub fn saved_at(&self) -> Option<SystemTime> {
        if self.platform == Platform::WiiU {
            return None;
        }
        if let Some(dir) = &self.title_dir {
            return crate::n3ds::newest(dir);
        }
        std::fs::metadata(self.sav()).and_then(|m| m.modified()).ok().max(newest_save(&self.game_dir()))
    }

    /// Où le moteur RPG Maker range les fichiers de ce jeu ; il crée ce dossier au premier lancement.
    fn rpgm_dir(&self) -> Option<PathBuf> {
        std::fs::read_dir(self.game_dir().join("mkxp-z/Saves")).ok()?.flatten().map(|e| e.path()).find(|p| p.is_dir())
    }

    /// Reprend des sauvegardes RPG Maker faites hors de ReBoy ; celles du même nom restent en `.bak`.
    pub fn import_rpgm(&self, files: &[PathBuf]) -> Result<(), String> {
        let dir = self.rpgm_dir().ok_or("lance d'abord le jeu une fois, puis réessaie")?;
        for f in files {
            if !crate::rpgm::is_save(f) {
                return Err("ce fichier n'est pas une sauvegarde RPG Maker".into());
            }
            let data = std::fs::read(f).map_err(|e| e.to_string())?;
            let target = dir.join(f.file_name().unwrap_or_default());
            if target.exists() {
                let mut bak = target.clone().into_os_string();
                bak.push(".bak");
                std::fs::copy(&target, bak).map_err(|e| e.to_string())?;
            }
            write_atomic(&target, &data).map_err(|e| e.to_string())?;
        }
        Ok(())
    }

    pub fn state(&self, slot: usize) -> PathBuf {
        self.state_dir.join(format!("{}.state{slot}", self.base))
    }

    pub fn thumb(&self, slot: usize) -> PathBuf {
        self.state_dir.join(format!("{}.state{slot}.png", self.base))
    }

    /// Autres profils qui ont une sauvegarde de ce jeu, la plus récente d'abord.
    pub fn other_profiles(&self, game: &Game, profile: &str) -> Vec<String> {
        let start = safe_file_name(&format!("{} - ", game.title)) + " ";
        let mut found: Vec<(SystemTime, String)> = std::fs::read_dir(&self.save_dir)
            .into_iter()
            .flatten()
            .flatten()
            .filter_map(|e| {
                let who = save_name(game.platform, &e)?.strip_prefix(&start)?.to_string();
                let time = if game.platform == Platform::Rpgm { newest_save(&e.path())? } else { e.metadata().and_then(|m| m.modified()).unwrap_or(std::time::UNIX_EPOCH) };
                (!who.contains(" - ") && who != safe_file_name(profile)).then_some((time, who))
            })
            .collect();
        found.sort_by(|a, b| b.cmp(a));
        found.into_iter().map(|(_, n)| n).collect()
    }

    /// Remplace la sauvegarde par un fichier choisi (.sav, ou .dsv de DeSmuME) ; l'ancienne reste en `.sav.bak`.
    pub fn import(&self, file: &Path) -> Result<(), String> {
        let mut data = std::fs::read(file).map_err(|e| e.to_string())?;
        if data.ends_with(b"|-DESMUME SAVE-|") && data.len() > DESMUME_FOOTER {
            data.truncate(data.len() - DESMUME_FOOTER);
        }
        if self.platform == Platform::N64 && data.len() != N64_SAVE && data.len() > N64_EEPROM {
            return Err("pour la N64, prends le fichier .srm de RetroArch, le .sav de ReBoy ou un fichier .eep".into());
        }
        if data.len() < 512 || data.len() > 16 << 20 {
            return Err("ce fichier n'est pas une sauvegarde de cartouche".into());
        }
        self.backup();
        write_atomic(&self.sav(), &data).map_err(|e| e.to_string())
    }

    /// Copie de la sauvegarde telle qu'elle était avant la partie.
    pub fn backup(&self) {
        let sav = self.sav();
        if sav.is_file() {
            let _ = std::fs::copy(&sav, sav.with_file_name(format!("{}.sav.bak", self.base)));
        }
    }
}

/// « Jeu - Profil » d'après un élément du dossier des sauvegardes.
fn save_name(p: Platform, e: &std::fs::DirEntry) -> Option<String> {
    let name = e.file_name().to_string_lossy().into_owned();
    if p == Platform::Rpgm {
        return e.path().is_dir().then_some(name);
    }
    name.strip_suffix(".sav").map(str::to_string)
}

fn newest_save(dir: &Path) -> Option<SystemTime> {
    std::fs::read_dir(dir)
        .ok()?
        .flatten()
        .filter_map(|e| match e.path() {
            p if p.is_dir() => newest_save(&p),
            p if crate::rpgm::is_save(&p) => e.metadata().and_then(|m| m.modified()).ok(),
            _ => None,
        })
        .max()
}

/// Ce que DeSmuME ajoute à la fin de ses `.dsv`.
const DESMUME_FOOTER: usize = 122;

/// N64 : son moteur range toutes les puces de sauvegarde dans un fichier, l'EEPROM d'abord (celle d'un `.eep`).
const N64_SAVE: usize = 296_960;
const N64_EEPROM: usize = 2048;

/// Noms de profils présents dans les sauvegardes, dont celles venues du téléphone.
pub fn known_profiles(root: &Path) -> Vec<String> {
    let mut names: Vec<String> = Platform::ALL
        .into_iter()
        .filter_map(|p| Some((p, std::fs::read_dir(root.join("saves").join(p.id())).ok()?)))
        .flat_map(|(p, d)| {
            d.flatten().filter_map(move |e| match p {
                Platform::WiiU => e.path().is_dir().then(|| e.file_name().to_string_lossy().into_owned()),
                _ => Some(save_name(p, &e)?.rsplit_once(" - ")?.1.to_string()),
            })
        })
        .collect();
    names.sort();
    names.dedup();
    names
}

pub fn write_png(path: &Path, w: u32, h: u32, rgba: &[u8]) -> Result<(), String> {
    let mut out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut out, w, h);
        enc.set_color(png::ColorType::Rgba);
        enc.set_depth(png::BitDepth::Eight);
        let mut wr = enc.write_header().map_err(|e| e.to_string())?;
        wr.write_image_data(rgba).map_err(|e| e.to_string())?;
    }
    write_atomic(path, &out).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_match_android() {
        assert_eq!(safe_file_name("Zelda: Link's? - Joueur 1"), "Zelda_ Link's_ - Joueur 1");
        assert_eq!(safe_file_name("  "), "ReBoy");
    }

    #[test]
    fn saves_of_other_profiles_and_import() {
        let root = std::env::temp_dir().join(format!("reboy-prof-{}", std::process::id()));
        let game = Game::from_path(Path::new("/x/3784 - Pokemon - Version Platine (FR)(EXiMiUS).nds")).unwrap();
        let theirs = SavePaths::new(&root, &game, "Merniss");
        let mut dsv = vec![7u8; 1024 + DESMUME_FOOTER];
        let n = dsv.len();
        dsv[n - 16..].copy_from_slice(b"|-DESMUME SAVE-|");
        std::fs::create_dir_all(&root).unwrap();
        std::fs::write(root.join("a.dsv"), &dsv).unwrap();
        theirs.import(&root.join("a.dsv")).unwrap();
        assert_eq!(std::fs::read(theirs.sav()).unwrap(), [7u8; 1024]);
        assert_eq!(theirs.sav().file_name().unwrap(), "3784 - Pokemon - Version Platine - Merniss.sav");
        assert_eq!(SavePaths::new(&root, &game, "Joueur 1").other_profiles(&game, "Joueur 1"), ["Merniss"]);
        assert!(theirs.other_profiles(&game, "Merniss").is_empty());
        assert_eq!(known_profiles(&root), ["Merniss"]);
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn rpg_maker_saves_are_folders() {
        let root = std::env::temp_dir().join(format!("reboy-rpgm-saves-{}", std::process::id()));
        let game = Game { path: "/x/Pokémon Z/Game.ini".into(), title: "Pokémon Z".into(), platform: Platform::Rpgm };
        let p = SavePaths::new(&root, &game, "Merniss");
        std::fs::create_dir_all(&root).unwrap();
        let from = root.join("Game.rxdata");
        std::fs::write(&from, b"un").unwrap();
        assert!(p.import_rpgm(std::slice::from_ref(&from)).is_err());
        let dir = p.game_dir().join("mkxp-z/Saves/Pokemon Z");
        std::fs::create_dir_all(&dir).unwrap();
        assert!(p.saved_at().is_none());
        p.import_rpgm(std::slice::from_ref(&from)).unwrap();
        std::fs::write(&from, b"deux").unwrap();
        p.import_rpgm(std::slice::from_ref(&from)).unwrap();
        assert_eq!(std::fs::read(dir.join("Game.rxdata")).unwrap(), b"deux");
        assert_eq!(std::fs::read(dir.join("Game.rxdata.bak")).unwrap(), b"un");
        assert!(p.saved_at().is_some());
        assert_eq!(SavePaths::new(&root, &game, "Joueur 1").other_profiles(&game, "Joueur 1"), ["Merniss"]);
        assert_eq!(known_profiles(&root), ["Merniss"]);
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn one_wii_u_per_profile() {
        let root = std::env::temp_dir().join(format!("reboy-wiiu-saves-{}", std::process::id()));
        let game = |n: &str| Game { path: format!("/x/{n}.wua").into(), title: n.into(), platform: Platform::WiiU };
        let a = SavePaths::new(&root, &game("Kart"), "Merniss");
        assert_eq!(a.game_dir(), SavePaths::new(&root, &game("Zelda"), "Merniss").game_dir());
        assert_ne!(a.game_dir(), SavePaths::new(&root, &game("Kart"), "Joueur 1").game_dir());
        std::fs::create_dir_all(a.game_dir()).unwrap();
        assert_eq!(known_profiles(&root), ["Merniss"]);
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn atomic_write_replaces() {
        let dir = std::env::temp_dir().join(format!("reboy-test-{}", std::process::id()));
        let f = dir.join("a.sav");
        write_atomic(&f, b"un").unwrap();
        write_atomic(&f, b"deux").unwrap();
        assert_eq!(std::fs::read(&f).unwrap(), b"deux");
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 1);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
