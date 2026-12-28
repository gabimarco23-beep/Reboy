//! Bibliothèque : les dossiers choisis, parcourus par extension. Un jeu RPG Maker est un dossier entier.

use crate::platform::Platform;
use std::io::Read;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, PartialEq)]
pub struct Game {
    pub path: PathBuf,
    pub title: String,
    pub platform: Platform,
}

impl Game {
    pub fn from_path(path: &Path) -> Option<Game> {
        if is_rpg_maker(path) {
            let dir = path.parent()?.file_name()?.to_string_lossy();
            return Some(Game { path: path.to_path_buf(), title: pretty_title(&format!("{dir}.dir")), platform: Platform::Rpgm });
        }
        let platform = Platform::from_extension(path.extension()?.to_str()?)?;
        if platform == Platform::N3ds && is_3d_model(path) {
            return None;
        }
        let name = path.file_name()?.to_string_lossy();
        Some(Game { path: path.to_path_buf(), title: pretty_title(&name), platform })
    }

    /// Titre affiché, sans le numéro des collections : « 3784 - Pokemon » → « Pokemon ».
    /// `title` le garde, car il nomme les sauvegardes, comme sur le téléphone.
    pub fn label(&self) -> &str {
        without_number(&self.title)
    }

    pub fn key(&self) -> String {
        self.path.to_string_lossy().into_owned()
    }
}

/// `Game.ini` d'un jeu RPG Maker XP, VX ou VX Ace : d'autres programmes ont un fichier du même nom.
fn is_rpg_maker(path: &Path) -> bool {
    if !path.file_name().is_some_and(|n| n.eq_ignore_ascii_case("Game.ini")) {
        return false;
    }
    let mut start = vec![];
    let read = std::fs::File::open(path).and_then(|f| f.take(4096).read_to_end(&mut start));
    // Certains jeux l'écrivent en UTF-16
    let text = String::from_utf8_lossy(&start).replace('\0', "").to_lowercase();
    read.is_ok() && (text.contains("rgss") || text.contains("scripts="))
}

/// Les objets 3D de 3D Studio finissent aussi par `.3ds` ; un jeu a « NCSD » ou « NCCH » dans son en-tête.
fn is_3d_model(path: &Path) -> bool {
    let mut start = [0; 0x104];
    let read = std::fs::File::open(path).and_then(|mut f| f.read(&mut start));
    read.is_ok() && start.starts_with(b"MM") && !matches!(&start[0x100..], b"NCSD" | b"NCCH")
}

/// « Pokemon - Emeraude (France).gba » → « Pokemon - Emeraude ». Même règle que sur Android.
pub fn pretty_title(file_name: &str) -> String {
    let stem = file_name.rsplit_once('.').map_or(file_name, |(s, _)| s);
    let t = strip_tags(stem).replace('_', " ");
    let t = t.trim();
    if t.is_empty() { file_name.to_string() } else { t.to_string() }
}

pub fn without_number(s: &str) -> &str {
    match s.split_once(" - ") {
        Some((n, rest)) if n.len() == 4 && n.bytes().all(|b| b.is_ascii_digit()) && !rest.trim().is_empty() => rest.trim(),
        _ => s,
    }
}

/// Retire les mentions entre parenthèses ou crochets, avec les espaces qui les précèdent.
pub fn strip_tags(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < chars.len() {
        if matches!(chars[i], '(' | '[') {
            if let Some(end) = chars[i + 1..].iter().position(|c| matches!(c, ')' | ']')) {
                out.truncate(out.trim_end().len());
                i += end + 2;
                continue;
            }
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

/// Tous les jeux des dossiers, quelle que soit leur console, et ceux ajoutés un par un.
pub fn scan(folders: &[PathBuf], files: &[PathBuf]) -> Vec<Game> {
    let mut games: Vec<Game> = files.iter().filter(|f| f.is_file()).filter_map(|f| Game::from_path(f)).collect();
    for dir in folders {
        walk(dir, 0, &mut games);
    }
    // Un dossier peut en contenir un autre de la liste
    let mut seen = std::collections::HashSet::new();
    games.retain(|g| seen.insert(g.path.clone()));
    games.sort_by_key(|g| (g.platform, g.label().to_lowercase()));
    games
}

const MAX_DEPTH: u32 = 8;

fn walk(dir: &Path, depth: u32, out: &mut Vec<Game>) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    let entries: Vec<_> = entries.flatten().collect();
    // Jeu RPG Maker : ses milliers d'images et ses outils ne sont pas à parcourir
    if let Some(ini) = entries.iter().map(|e| e.path()).find(|p| is_rpg_maker(p)) {
        out.extend(Game::from_path(&ini));
        return;
    }
    for e in entries {
        let path = e.path();
        let is_dir = match e.file_type() {
            Ok(t) if t.is_symlink() => path.is_dir(),
            Ok(t) => t.is_dir(),
            Err(_) => continue,
        };
        if !is_dir {
            out.extend(Game::from_path(&path));
        } else if depth < MAX_DEPTH && !skipped(&e.file_name().to_string_lossy()) {
            walk(&path, depth + 1, out);
        }
    }
}

/// Dossiers du système, longs à parcourir et sans jeux.
fn skipped(name: &str) -> bool {
    name.starts_with(['.', '$']) || ["Windows", "AppData", "node_modules", "System Volume Information"].iter().any(|n| name.eq_ignore_ascii_case(n))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn titles() {
        assert_eq!(pretty_title("Pokemon - Emeraude (France).gba"), "Pokemon - Emeraude");
        assert_eq!(pretty_title("Mario_Kart [!] (E).nds"), "Mario Kart");
        assert_eq!(pretty_title("(x).gb"), "(x).gb");
        assert_eq!(pretty_title("Demi (ouvert.gb"), "Demi (ouvert");
    }

    #[test]
    fn collection_numbers() {
        assert_eq!(without_number("3784 - Pokemon - Version Platine"), "Pokemon - Version Platine");
        assert_eq!(without_number("1942 - "), "1942 - ");
        assert_eq!(without_number("Pokemon - Or"), "Pokemon - Or");
    }

    #[test]
    fn rpg_maker_games_are_folders() {
        let dir = std::env::temp_dir().join(format!("reboy-rpgm-{}", std::process::id()));
        for (f, text) in [("Pokémon Z V2.12 - Français/Game.ini", "[Game]\r\nLibrary=RGSS102E.dll\r\nScripts=Data\\Scripts.rxdata"), ("Pokémon Z V2.12 - Français/Data/roms/a.gba", "x"), ("autre/game.ini", "[Video]")] {
            let f = dir.join(f);
            std::fs::create_dir_all(f.parent().unwrap()).unwrap();
            std::fs::write(f, text).unwrap();
        }
        let games = scan(std::slice::from_ref(&dir), &[]);
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(games.len(), 1);
        assert_eq!((games[0].platform, games[0].title.as_str()), (Platform::Rpgm, "Pokémon Z V2.12 - Français"));
        assert!(games[0].path.ends_with("Game.ini"));
    }

    #[test]
    fn one_folder_for_every_console() {
        let dir = std::env::temp_dir().join(format!("reboy-scan-{}", std::process::id()));
        for f in ["NDS/a.nds", "GBA GBC/or/b.gbc", "GBA GBC/c.GBA", "GBA GBC/c.sav", "3DS/d.3ds", "$RECYCLE.BIN/e.gba"] {
            let f = dir.join(f);
            std::fs::create_dir_all(f.parent().unwrap()).unwrap();
            std::fs::write(f, b"x").unwrap();
        }
        std::fs::write(dir.join("3DS/chaise.3ds"), b"MM objet 3D").unwrap();
        let games = scan(&[dir.join("NDS"), dir.clone()], &[dir.join("NDS/a.nds"), dir.join("absent.gba")]);
        std::fs::remove_dir_all(&dir).unwrap();
        let found: Vec<_> = games.iter().map(|g| (g.platform, g.title.as_str())).collect();
        assert_eq!(found, [(Platform::Gba, "c"), (Platform::Gbc, "b"), (Platform::Nds, "a"), (Platform::N3ds, "d")]);
    }
}
