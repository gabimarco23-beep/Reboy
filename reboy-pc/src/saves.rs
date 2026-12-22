//! Dossier ReBoy de l'ordinateur, rangé comme celui du téléphone :
//!
//! - saves/<console>/« Jeu - Profil.sav » : la sauvegarde de la cartouche
//! - states/<console>/« Jeu - Profil.stateN » : les sauvegardes rapides et leur aperçu .png
//! - screenshots/, covers/

use crate::library::Game;
use std::io::Write;
use std::path::{Path, PathBuf};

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
}

impl SavePaths {
    pub fn new(root: &Path, game: &Game, profile: &str) -> SavePaths {
        SavePaths {
            base: safe_file_name(&format!("{} - {}", game.title, profile)),
            save_dir: root.join("saves").join(game.platform.id()),
            state_dir: root.join("states").join(game.platform.id()),
        }
    }

    pub fn sav(&self) -> PathBuf {
        self.save_dir.join(format!("{}.sav", self.base))
    }

    pub fn state(&self, slot: usize) -> PathBuf {
        self.state_dir.join(format!("{}.state{slot}", self.base))
    }

    pub fn thumb(&self, slot: usize) -> PathBuf {
        self.state_dir.join(format!("{}.state{slot}.png", self.base))
    }

    /// Copie de la sauvegarde telle qu'elle était avant la partie.
    pub fn backup(&self) {
        let sav = self.sav();
        if sav.is_file() {
            let _ = std::fs::copy(&sav, sav.with_file_name(format!("{}.sav.bak", self.base)));
        }
    }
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
