//! Jeux 3DS : ce qu'Azahar demande de particulier. Il range lui-même les sauvegardes dans une carte SD
//! virtuelle, `saves/3ds/Azahar/sdmc`, la même que sur le téléphone. Elle est commune à tous les profils.

use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

/// Numéros de console et de carte SD d'un émulateur.
const ID0: &str = "00000000000000000000000000000000";

/// Identifiant du jeu lu dans son en-tête. Absent des jeux compressés (.z3ds…) et des programmes maison (.3dsx).
fn title_id(rom: &Path) -> Option<u64> {
    let mut head = [0; 0x120];
    let mut f = std::fs::File::open(rom).ok()?;
    f.seek(SeekFrom::Start(0)).ok()?;
    f.read_exact(&mut head).ok()?;
    let at = match &head[0x100..0x104] {
        b"NCSD" => 0x108, // .3ds, .cci
        b"NCCH" => 0x118, // .cxi
        _ => return None,
    };
    Some(u64::from_le_bytes(head[at..at + 8].try_into().ok()?)).filter(|id| *id != 0)
}

fn sdmc(root: &Path) -> PathBuf {
    root.join("saves/3ds/Azahar/sdmc")
}

/// Dix lettres au plus, comme sur la console (en UTF-16).
pub fn short_name(name: &str) -> String {
    let mut n = 0;
    name.trim().chars().take_while(|c| { n += c.len_utf16(); n <= 10 }).collect()
}

/// Écrit le nom du joueur dans les réglages de la console, le fichier « config » du système. Azahar le crée au
/// premier lancement : faux tant qu'il n'existe pas.
pub fn set_username(root: &Path, name: &str) -> bool {
    const BLOCK: u32 = 0x000A_0000;
    let file = root.join(format!("saves/3ds/Azahar/nand/data/{ID0}/sysdata/00010017/00000000/config"));
    let Ok(mut d) = std::fs::read(&file) else { return false };
    let u16_at = |d: &[u8], i: usize| Some(u16::from_le_bytes(d.get(i..i + 2)?.try_into().ok()?) as usize);
    let u32_at = |d: &[u8], i: usize| Some(u32::from_le_bytes(d.get(i..i + 4)?.try_into().ok()?));
    // Une ligne de 12 octets par réglage : numéro, place dans le fichier, taille, droits
    let Some(at) = (0..u16_at(&d, 0).unwrap_or(0)).map(|i| 4 + i * 12).find(|i| u32_at(&d, *i) == Some(BLOCK)) else { return false };
    let (Some(place), Some(0x1c)) = (u32_at(&d, at + 4), u16_at(&d, at + 8)) else { return false };
    let mut text = [0u8; 20];
    for (i, c) in name.encode_utf16().take(10).enumerate() {
        text[i * 2..i * 2 + 2].copy_from_slice(&c.to_le_bytes());
    }
    let Some(old) = d.get_mut(place as usize..place as usize + 20) else { return false };
    if *old == text {
        return true;
    }
    old.copy_from_slice(&text);
    crate::saves::write_atomic(&file, &d).is_ok()
}

/// Dossier où Azahar écrit la sauvegarde de ce jeu.
pub fn save_dir(root: &Path, rom: &Path) -> Option<PathBuf> {
    let id = title_id(rom)?;
    Some(sdmc(root).join(format!("Nintendo 3DS/{ID0}/{ID0}/title/{:08x}/{:08x}/data/00000001", id >> 32, id as u32)))
}

/// Date du fichier le plus récent d'un dossier de sauvegarde.
pub fn newest(dir: &Path) -> Option<SystemTime> {
    let date = |e: std::fs::DirEntry| {
        let path = e.path();
        if path.is_dir() { newest(&path) } else { e.metadata().and_then(|m| m.modified()).ok().filter(|_| !is_leftover(&path)) }
    };
    std::fs::read_dir(dir).ok()?.flatten().filter_map(date).max()
}

fn is_leftover(p: &Path) -> bool {
    p.extension().is_some_and(|e| e == "bak" || e == "tmp")
}

/// Reprend la carte SD d'Azahar, de Citra ou du téléphone : sauvegardes, mises à jour et contenus en plus.
/// Un fichier déjà présent et différent reste en `.bak`. Renvoie le nombre de fichiers repris.
pub fn import_sdmc(root: &Path, from: &Path) -> Result<usize, String> {
    let from = [from.to_path_buf(), from.join("sdmc"), from.join("Azahar/sdmc")]
        .into_iter()
        .find(|d| d.join("Nintendo 3DS").is_dir())
        .ok_or("ce dossier n'est pas une carte SD de 3DS : choisis le dossier « sdmc », celui qui contient « Nintendo 3DS »")?;
    let to = sdmc(root);
    std::fs::create_dir_all(&to).map_err(|e| e.to_string())?;
    if from.canonicalize().is_ok_and(|a| to.canonicalize().is_ok_and(|b| a == b)) {
        return Err("c'est déjà le dossier de ReBoy".into());
    }
    copy_dir(&from, &to).map_err(|e| e.to_string())
}

fn copy_dir(from: &Path, to: &Path) -> std::io::Result<usize> {
    std::fs::create_dir_all(to)?;
    let mut n = 0;
    for e in std::fs::read_dir(from)? {
        let (src, dst) = (e.as_ref().map(|e| e.path()), e.as_ref().map(|e| to.join(e.file_name())));
        let (Ok(src), Ok(dst)) = (src, dst) else { continue };
        if src.is_dir() {
            n += copy_dir(&src, &dst)?;
        } else if !is_leftover(&src) {
            let with = |end: &str| {
                let mut p = dst.clone().into_os_string();
                p.push(end);
                PathBuf::from(p)
            };
            // Copié à côté puis renommé : une coupure ne laisse pas une sauvegarde à moitié écrite
            std::fs::copy(&src, with(".tmp"))?;
            if dst.exists() && !same_content(&src, &dst)? {
                std::fs::rename(&dst, with(".bak"))?;
            }
            std::fs::rename(with(".tmp"), &dst)?;
            n += 1;
        }
    }
    Ok(n)
}

fn same_content(a: &Path, b: &Path) -> std::io::Result<bool> {
    // Au-delà de 16 Mo ce n'est plus une sauvegarde, mais un jeu ou une mise à jour : la taille suffit
    let (la, lb) = (std::fs::metadata(a)?.len(), std::fs::metadata(b)?.len());
    Ok(la == lb && (la > 16 << 20 || std::fs::read(a)? == std::fs::read(b)?))
}

/// Les messages d'Azahar sont en anglais ; ceux qui ne sont pas connus sont gardés tels quels.
pub fn explain(message: String) -> String {
    let m = message.to_lowercase();
    let has = |s: &str| m.contains(s);
    let text = if has("decrypted") || has("encrypted") {
        "Ce jeu est chiffré. Azahar, le moteur 3DS, ne lit que les jeux déchiffrés."
    } else if has("gba") {
        "C'est un jeu GBA de la console virtuelle 3DS : Azahar ne sait pas le lancer."
    } else if has("sse4.2") {
        "Le processeur de cet ordinateur est trop ancien pour la 3DS (il lui manque SSE4.2)."
    } else if has("format is not supported") || has("obtain loader") || has("load rom") {
        "Azahar, le moteur 3DS, ne reconnaît pas ce fichier : il est abîmé ou d'un format inconnu."
    } else if has("system archive") {
        return format!("Il manque à ce jeu un fichier du système de la 3DS : {}", message.rsplit(": ").next().unwrap_or(""));
    } else {
        return message;
    };
    text.into()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_save_folder() {
        let dir = std::env::temp_dir().join(format!("reboy-3ds-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let rom = |name: &str, magic: &[u8], at: usize| {
            let mut d = vec![0u8; 0x200];
            d[0x100..0x104].copy_from_slice(magic);
            d[at..at + 8].copy_from_slice(&0x0004_0000_0016_4800u64.to_le_bytes());
            std::fs::write(dir.join(name), d).unwrap();
            dir.join(name)
        };
        // Même chemin que SaveManager.n3dsTitleDataDir sur Android
        let end = format!("saves/3ds/Azahar/sdmc/Nintendo 3DS/{ID0}/{ID0}/title/00040000/00164800/data/00000001");
        for f in [rom("a.3ds", b"NCSD", 0x108), rom("a.cxi", b"NCCH", 0x118)] {
            assert!(save_dir(&dir, &f).unwrap().ends_with(&end));
        }
        assert!(save_dir(&dir, &rom("a.z3ds", b"????", 0x108)).is_none());
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn writes_the_player_name() {
        assert_eq!(short_name("  Une très longue partie"), "Une très l");
        assert_eq!(short_name("Léa"), "Léa");
        let root = std::env::temp_dir().join(format!("reboy-nom-{}", std::process::id()));
        assert!(!set_username(&root, "Léa"));
        let file = root.join(format!("saves/3ds/Azahar/nand/data/{ID0}/sysdata/00010017/00000000/config"));
        std::fs::create_dir_all(file.parent().unwrap()).unwrap();
        let mut d = vec![7u8; 0x100];
        d[0..2].copy_from_slice(&2u16.to_le_bytes());
        for (i, (id, at)) in [(0x000A_0002u32, 0u32), (0x000A_0000, 0x80)].into_iter().enumerate() {
            d[4 + i * 12..8 + i * 12].copy_from_slice(&id.to_le_bytes());
            d[8 + i * 12..12 + i * 12].copy_from_slice(&at.to_le_bytes());
            d[12 + i * 12..14 + i * 12].copy_from_slice(&0x1cu16.to_le_bytes());
        }
        std::fs::write(&file, &d).unwrap();
        assert!(set_username(&root, "Léa"));
        let new = std::fs::read(&file).unwrap();
        assert_eq!(new[0x80..0x88], [b'L', 0, 0xe9, 0, b'a', 0, 0, 0]);
        assert!(new[..0x80] == d[..0x80] && new[0x94..] == d[0x94..], "rien d'autre ne change");
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn imports_a_whole_sd_card() {
        let dir = std::env::temp_dir().join(format!("reboy-sdmc-{}", std::process::id()));
        let (phone, root) = (dir.join("phone"), dir.join("pc"));
        let save = "Nintendo 3DS/a/b/title/00040000/00164800/data/00000001/main";
        let write = |p: PathBuf, d: &[u8]| {
            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
            std::fs::write(p, d).unwrap();
        };
        write(phone.join("Azahar/sdmc").join(save), b"un");
        assert_eq!(import_sdmc(&root, &phone), Ok(1));
        assert_eq!(import_sdmc(&root, &phone.join("Azahar")), Ok(1));
        let here = sdmc(&root).join(save);
        assert!(!here.with_file_name("main.bak").exists(), "identique : rien à garder");
        write(phone.join("Azahar/sdmc").join(save), b"deux");
        assert_eq!(import_sdmc(&root, &phone.join("Azahar/sdmc")), Ok(1));
        assert_eq!(std::fs::read(&here).unwrap(), b"deux");
        assert_eq!(std::fs::read(here.with_file_name("main.bak")).unwrap(), b"un");
        assert!(newest(here.parent().unwrap()).is_some());
        assert!(import_sdmc(&root, &sdmc(&root)).is_err());
        assert!(import_sdmc(&root, &dir).is_err());
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
