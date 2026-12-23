//! Jeux RPG Maker : titre du jeu, pack de ressources commun (RTP) et sauvegardes faites hors de ReBoy.
//! Le dossier du jeu n'est jamais modifié.

use std::path::{Path, PathBuf};

/// Scripts lancés avant ceux de tous les jeux, donnés par le dossier système du moteur : écrire du texte au
/// clavier, et comprendre les vieux jeux (Ruby 1.8 et 1.9).
const SCRIPTS: [(&str, &str); 2] = [
    ("reboy_ruby_compat.rb", include_str!("../assets/reboy_ruby_compat.rb")),
    ("reboy_text_input.rb", include_str!("../assets/reboy_text_input.rb")),
];
/// Scripts fournis par le moteur, à activer aussi : noms de Ruby 1.8 et du premier mkxp.
const BUILT_IN: [&str; 2] = ["ruby_classic_wrap.rb", "mkxp_wrap.rb"];
const SAVES: [&str; 3] = ["rxdata", "rvdata", "rvdata2"];

/// Réglages du moteur qui activent ces scripts : le nom du fichier en hexadécimal.
pub fn script_options() -> impl Iterator<Item = String> {
    let names = SCRIPTS.iter().map(|s| s.0).chain(BUILT_IN);
    names.map(|n| format!("mkxp-z_preload-{}", n.bytes().map(|b| format!("{b:02x}")).collect::<String>()))
}

/// Valeur de `Game.ini`, dont l'encodage dépend du pays d'origine du jeu.
fn ini_value(ini: &Path, key: &str) -> Option<String> {
    let raw = std::fs::read(ini).ok()?;
    let text = match raw.strip_prefix(&[0xFF, 0xFE]) {
        Some(b) => String::from_utf16_lossy(&b.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect::<Vec<_>>()),
        None => String::from_utf8(raw).unwrap_or_else(|e| e.into_bytes().iter().map(|b| *b as char).collect()),
    };
    let value = text.lines().filter_map(|l| l.split_once('=')).find(|(k, _)| k.trim().eq_ignore_ascii_case(key))?.1.trim().to_string();
    (!value.is_empty()).then_some(value)
}

/// Prépare le dossier système du moteur. Renvoie ce que le joueur doit savoir.
pub fn prepare(system: &Path, ini: &Path) -> Vec<String> {
    let base = system.join("mkxp-z");
    for (name, script) in SCRIPTS {
        if let Err(e) = crate::saves::write_atomic(&base.join("Scripts/Preload").join(name), script.as_bytes()) {
            eprintln!("Script RPG Maker {name} : {e}");
        }
    }
    let mut notices = vec![];
    for name in ["RTP", "RTP1", "RTP2", "RTP3"].iter().filter_map(|k| ini_value(ini, k)) {
        // Un nom de dossier seulement, jamais un chemin
        if name.contains(['/', '\\', ':']) || name.starts_with('.') {
            continue;
        }
        let ours = base.join("RTP").join(&name);
        if ours.exists() {
            continue;
        }
        let done = installed_rtp(&name).is_some_and(|dir| {
            let part = base.join("RTP").join(format!(".{name}.part"));
            let _ = std::fs::remove_dir_all(&part);
            copy_dir(&dir, &part).and_then(|_| std::fs::rename(&part, &ours)).inspect_err(|e| eprintln!("RTP {name} : {e}")).is_ok()
        });
        if !done {
            notices.push(format!("Ce jeu cite le pack RPG Maker « {name} », absent de ce PC. Installe-le si des images ou des sons manquent."));
        }
    }
    notices
}

/// Pack installé sur Windows par le programme officiel.
fn installed_rtp(name: &str) -> Option<PathBuf> {
    let roots = ["CommonProgramFiles(x86)", "CommonProgramFiles"].iter().filter_map(std::env::var_os);
    roots.flat_map(|r| ["RGSS", "RGSS2", "RGSS3"].map(|v| PathBuf::from(&r).join("Enterbrain").join(v).join(name))).find(|p| p.is_dir())
}

fn copy_dir(from: &Path, to: &Path) -> std::io::Result<()> {
    std::fs::create_dir_all(to)?;
    for e in std::fs::read_dir(from)? {
        let e = e?;
        if e.file_type()?.is_dir() {
            copy_dir(&e.path(), &to.join(e.file_name()))?;
        } else {
            std::fs::copy(e.path(), to.join(e.file_name()))?;
        }
    }
    Ok(())
}

pub fn is_save(path: &Path) -> bool {
    path.extension().is_some_and(|x| SAVES.iter().any(|s| x.eq_ignore_ascii_case(s)))
}

/// Sauvegardes du même jeu lancé par son `Game.exe`, rangées par Windows sous le titre du jeu.
pub fn windows_saves(ini: &Path) -> Vec<PathBuf> {
    let roots = [std::env::var_os("APPDATA").map(PathBuf::from), std::env::var_os("USERPROFILE").map(|p| PathBuf::from(p).join("Saved Games"))];
    let Some(title) = ini_value(ini, "Title") else { return vec![] };
    if title.contains(['/', '\\', ':']) || title.starts_with('.') {
        return vec![];
    }
    roots
        .into_iter()
        .flatten()
        .filter_map(|r| std::fs::read_dir(r.join(&title)).ok())
        .map(|d| d.flatten().map(|e| e.path()).filter(|p| p.is_file() && is_save(p)).collect::<Vec<_>>())
        .find(|v| !v.is_empty())
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_game_ini() {
        let dir = std::env::temp_dir().join(format!("reboy-ini-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let ini = dir.join("Game.ini");
        std::fs::write(&ini, b"[Game]\r\nTitle=Pok\xE9mon Z\r\nRTP=Standard\r\nRTP2=\r\nRTP3=../x\r\n").unwrap();
        assert_eq!(ini_value(&ini, "title").as_deref(), Some("Pokémon Z"));
        let system = dir.join("system");
        assert_eq!(prepare(&system, &ini).len(), 1);
        // Le pack est là : plus rien à dire
        std::fs::create_dir_all(system.join("mkxp-z/RTP/Standard")).unwrap();
        assert!(prepare(&system, &ini).is_empty());
        std::fs::remove_dir_all(&dir).unwrap();
        assert!(script_options().any(|o| o == "mkxp-z_preload-7265626f795f746578745f696e7075742e7262"));
        assert!(is_save(Path::new("Game.RXDATA")) && !is_save(Path::new("a.exe")));
    }
}
