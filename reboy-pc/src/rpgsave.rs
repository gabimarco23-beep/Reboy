//! Sauvegardes d'un jeu RPG Maker vues comme un seul fichier, pour les partager avec le téléphone.
//!
//! Le jeu en écrit plusieurs dans `saves/rpgm/« Jeu - Profil »/mkxp-z/Saves/<titre>/`. Mises bout à bout dans un
//! ordre fixe, elles ont la même empreinte sur les deux appareils. Format : voir docs/sync-protocol.md.
//! Même code sur Android : `sync/RpgSaves.kt`.

use crate::rpgm::is_save;
use crate::saves::write_atomic;
use std::collections::{BTreeMap, HashSet};
use std::io;
use std::path::{Path, PathBuf};
use std::time::SystemTime;

const MAGIC: &[u8] = b"RBRP1";
const FOLDER: &str = "mkxp-z/Saves";
const DEPTH: usize = 4;

/// Chemin dans `FOLDER`, avec des `/` : « Titre-/Game.rxdata ».
type Files = BTreeMap<String, Vec<u8>>;

pub struct Pack {
    pub data: Vec<u8>,
    pub date: Option<SystemTime>,
}

/// `dir` est le dossier « Jeu - Profil ». `None` : pas de sauvegarde, ou plus de `max` octets en tout.
pub fn pack(dir: &Path, max: usize) -> io::Result<Option<Pack>> {
    let mut found = vec![];
    walk(&dir.join(FOLDER), "", &mut found);
    let size: u64 = found.iter().map(|(_, p)| p.metadata().map_or(0, |m| m.len())).sum();
    if found.is_empty() || size > max as u64 {
        return Ok(None);
    }
    let mut date = None;
    let mut files = Files::new();
    for (name, path) in found {
        date = date.max(path.metadata()?.modified().ok());
        files.insert(name, std::fs::read(path)?);
    }
    let data = join(&files);
    Ok((data.len() <= max).then_some(Pack { data, date }))
}

/// Met les sauvegardes de `data` à la place de celles de `dir`. Les anciennes vont dans `aside`, sinon à côté en `.bak`.
pub fn unpack(dir: &Path, data: &[u8], aside: Option<&Path>, date: Option<SystemTime>) -> io::Result<()> {
    let new = split(data).ok_or(io::ErrorKind::InvalidData)?;
    let base = dir.join(FOLDER);
    let mut old = vec![];
    walk(&base, "", &mut old);
    if let Some(aside) = aside {
        for (name, path) in &old {
            write_atomic(&aside.join(name), &std::fs::read(path)?)?;
        }
    }
    let bak = |path: &Path| {
        let mut p = path.to_path_buf().into_os_string();
        p.push(".bak");
        PathBuf::from(p)
    };
    for (name, content) in &new {
        let path = base.join(name);
        match std::fs::read(&path) {
            Ok(d) if d == *content => continue,
            Ok(d) if aside.is_none() => write_atomic(&bak(&path), &d)?,
            Ok(_) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(e),
        }
        write_atomic(&path, content)?;
        if let Some(date) = date {
            let _ = std::fs::File::options().write(true).open(&path).and_then(|f| f.set_modified(date));
        }
    }
    let kept: HashSet<String> = new.keys().map(|n| n.to_lowercase()).collect();
    for (name, path) in old.iter().filter(|(n, _)| !kept.contains(&n.to_lowercase())) {
        debug_assert!(valid(name));
        std::fs::rename(path, bak(path))?;
    }
    Ok(())
}

fn walk(dir: &Path, start: &str, out: &mut Vec<(String, PathBuf)>) {
    for e in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let Some(name) = e.file_name().to_str().map(|n| format!("{start}{n}")) else { continue };
        let path = e.path();
        if path.is_dir() {
            if name.split('/').count() < DEPTH {
                walk(&path, &format!("{name}/"), out);
            }
        } else if valid(&name) {
            out.push((name, path));
        }
    }
}

/// Aucun nom ne peut sortir du dossier des sauvegardes, ni être refusé par Windows.
fn valid(name: &str) -> bool {
    let parts: Vec<&str> = name.split('/').collect();
    (2..=DEPTH).contains(&parts.len())
        && name.len() <= 1000
        && is_save(Path::new(name))
        && parts.iter().all(|p| {
            !p.is_empty() && !p.starts_with('.') && !p.ends_with(['.', ' ']) && !p.chars().any(|c| c.is_control() || "\\:*?\"<>|".contains(c))
        })
}

fn join(files: &Files) -> Vec<u8> {
    let mut out = MAGIC.to_vec();
    for (name, data) in files {
        out.extend((name.len() as u16).to_le_bytes());
        out.extend(name.as_bytes());
        out.extend((data.len() as u32).to_le_bytes());
        out.extend(data);
    }
    out
}

fn split(data: &[u8]) -> Option<Files> {
    let mut rest = data.strip_prefix(MAGIC)?;
    let mut take = |n: usize| {
        let (a, b) = rest.split_at_checked(n)?;
        rest = b;
        Some(a)
    };
    let mut files = Files::new();
    let mut seen = HashSet::new();
    while let Some(len) = take(2) {
        let len = u16::from_le_bytes(len.try_into().ok()?) as usize;
        let name = std::str::from_utf8(take(len)?).ok()?.to_string();
        let size = u32::from_le_bytes(take(4)?.try_into().ok()?) as usize;
        let content = take(size)?.to_vec();
        // Windows ne distingue pas les majuscules : deux noms trop proches s'écraseraient
        if !valid(&name) || !seen.insert(name.to_lowercase()) {
            return None;
        }
        files.insert(name, content);
    }
    // Même écriture des deux côtés, sinon les empreintes ne se rejoindraient jamais
    (!files.is_empty() && join(&files) == data).then_some(files)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_stay_inside() {
        assert!(valid("Pokémon Z-/Game.rxdata") && valid("T-/Save/Save01.rvdata2"));
        for n in ["Game.rxdata", "../Game.rxdata", "T/../Game.rxdata", "T//a.rxdata", "/T/a.rxdata", "T/a.exe", "T/a.rxdata.bak", "T\\a/b.rxdata", "C:/a.rxdata", "T./a.rxdata", "a/b/c/d/e.rxdata"] {
            assert!(!valid(n), "{n}");
        }
    }

    #[test]
    fn damaged_packs_are_refused() {
        let one = |n: &str| join(&Files::from([(n.to_string(), b"x".to_vec())]));
        assert!(split(&one("T/a.rxdata")).is_some());
        for bad in [b"".to_vec(), MAGIC.to_vec(), one("../a.rxdata"), one("T/a.rxdata")[..12].to_vec(), [one("T/a.rxdata"), vec![9]].concat()] {
            assert!(split(&bad).is_none());
        }
        let twice = Files::from([("T/A.rxdata".to_string(), vec![1]), ("T/a.rxdata".to_string(), vec![2])]);
        assert!(split(&join(&twice)).is_none());
    }

    #[test]
    fn replaces_a_whole_game() {
        let root = std::env::temp_dir().join(format!("reboy-rpgsave-{}", std::process::id()));
        let (a, b) = (root.join("a"), root.join("b"));
        let write = |d: &Path, n: &str, t: &str| write_atomic(&d.join(FOLDER).join(n), t.as_bytes()).unwrap();
        let read = |d: &Path, n: &str| std::fs::read_to_string(d.join(FOLDER).join(n)).ok();
        assert!(pack(&a, 1000).unwrap().is_none());
        write(&a, "T-/Game.rxdata", "partie");
        write(&a, "T-/keys.txt", "non");
        write(&b, "T-/Game.rxdata", "vieille");
        write(&b, "T-/Game2.rxdata", "en trop");
        let p = pack(&a, 1000).unwrap().unwrap();
        unpack(&b, &p.data, None, p.date).unwrap();
        assert_eq!(pack(&b, 1000).unwrap().unwrap().data, p.data);
        assert_eq!(read(&b, "T-/Game.rxdata.bak").as_deref(), Some("vieille"));
        assert_eq!(read(&b, "T-/Game2.rxdata.bak").as_deref(), Some("en trop"));
        assert!(pack(&a, 10).unwrap().is_none(), "trop gros");
        write(&a, "T-/Game.rxdata", "suite");
        unpack(&b, &pack(&a, 1000).unwrap().unwrap().data, Some(&root.join("mis de côté")), None).unwrap();
        assert_eq!(std::fs::read_to_string(root.join("mis de côté/T-/Game.rxdata")).unwrap(), "partie");
        assert_eq!(read(&b, "T-/Game.rxdata").as_deref(), Some("suite"));
        std::fs::remove_dir_all(root).unwrap();
    }
}
