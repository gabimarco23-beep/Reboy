//! Bibliothèque : les dossiers choisis pour chaque console, parcourus par extension.

use crate::platform::Platform;
use crate::settings::Settings;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, PartialEq)]
pub struct Game {
    pub path: PathBuf,
    pub title: String,
    pub platform: Platform,
}

impl Game {
    pub fn from_path(path: &Path) -> Option<Game> {
        let platform = Platform::from_extension(path.extension()?.to_str()?)?;
        let name = path.file_name()?.to_string_lossy();
        Some(Game { path: path.to_path_buf(), title: pretty_title(&name), platform })
    }

    pub fn key(&self) -> String {
        self.path.to_string_lossy().into_owned()
    }
}

/// « Pokemon - Emeraude (France).gba » → « Pokemon - Emeraude ». Même règle que sur Android.
pub fn pretty_title(file_name: &str) -> String {
    let stem = file_name.rsplit_once('.').map_or(file_name, |(s, _)| s);
    let t = strip_tags(stem).replace('_', " ");
    let t = t.trim();
    if t.is_empty() { file_name.to_string() } else { t.to_string() }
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

pub fn scan(settings: &Settings) -> Vec<Game> {
    let mut games = Vec::new();
    for p in Platform::ALL {
        for dir in &settings.console(p).folders {
            walk(dir, p, 0, &mut games);
        }
    }
    games.sort_by_key(|g| (g.platform, g.title.to_lowercase()));
    games.dedup_by(|a, b| a.path == b.path);
    games
}

fn walk(dir: &Path, platform: Platform, depth: u32, out: &mut Vec<Game>) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    for e in entries.flatten() {
        let path = e.path();
        if path.is_dir() {
            if depth < 4 {
                walk(&path, platform, depth + 1, out);
            }
        } else if let Some(g) = Game::from_path(&path).filter(|g| g.platform == platform) {
            out.push(g);
        }
    }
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
}
