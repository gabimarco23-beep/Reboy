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
        if let Some(dir) = wii_u_folder(path) {
            let meta = std::fs::read_to_string(dir.join("meta/meta.xml")).unwrap_or_default();
            // Mises à jour (0005000E) et DLC (0005000C) : des dossiers de même forme, mais pas des jeux
            if xml(&meta, "title_id").is_some_and(|id| ["0005000e", "0005000c"].iter().any(|t| id.to_ascii_lowercase().starts_with(t))) {
                return None;
            }
            let title = ["longname_fr", "longname_en"].iter().find_map(|n| xml(&meta, n));
            let title = title.or_else(|| Some(pretty_title(&format!("{}.dir", dir.file_name()?.to_string_lossy()))))?;
            return Some(Game { path: path.to_path_buf(), title, platform });
        }
        if has_ext(path, "tmd") {
            return wii_u_nus(path);
        }
        if has_ext(path, "iso") && !is_wii_u_disc(path) {
            return None;
        }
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

    /// Ce qui manque au jeu pour démarrer. Son moteur, lui, s'arrête sans rien dire.
    pub fn missing(&self) -> Option<String> {
        if !has_ext(&self.path, "tmd") {
            return None;
        }
        let dir = self.path.parent()?;
        let tmd = Tmd::read(&self.path)?;
        let apps: Vec<String> = tmd.contents.iter().map(|id| format!("{id:08x}.app")).filter(|n| !dir.join(n).is_file()).collect();
        let what = match &apps[..] {
            _ if !dir.join("title.tik").is_file() => "le fichier title.tik, sa clé".to_string(),
            [] => return None,
            [one] => format!("le fichier {one}"),
            [first, ..] => format!("{} fichiers, dont {first}", apps.len()),
        };
        Some(format!("Ce jeu est incomplet : il manque {what}.\n\nDossier : {}", dir.display()))
    }

    /// Image d'un disque Wii U : illisible sans sa clé.
    pub fn is_wii_u_image(&self) -> bool {
        self.platform == Platform::WiiU && ["wud", "wux", "iso"].iter().any(|x| has_ext(&self.path, x))
    }

    pub fn key(&self) -> String {
        self.path.to_string_lossy().into_owned()
    }
}

/// Dossier d'un jeu Wii U, d'après son programme : `Jeu/code/programme.rpx`, avec `Jeu/content` ou `Jeu/meta`.
/// Un `.rpx` seul est un petit programme indépendant (homebrew).
fn wii_u_folder(rpx: &Path) -> Option<&Path> {
    if !rpx.extension()?.eq_ignore_ascii_case("rpx") {
        return None;
    }
    let code = rpx.parent().filter(|d| d.file_name().is_some_and(|n| n.eq_ignore_ascii_case("code")))?;
    code.parent().filter(|d| d.join("meta").is_dir() || d.join("content").is_dir())
}

fn has_ext(path: &Path, ext: &str) -> bool {
    path.extension().is_some_and(|e| e.eq_ignore_ascii_case(ext))
}

/// Jeu Wii U tel que la console le télécharge : un dossier de fichiers `.app` et `.h3`, décrit par `title.tmd`.
fn wii_u_nus(path: &Path) -> Option<Game> {
    let tmd = Tmd::read(path).filter(|t| !t.is_extra())?;
    let dir = path.parent()?;
    let name = dir.file_name().map_or_else(|| format!("{:016X}", tmd.title_id), |n| n.to_string_lossy().into_owned());
    Some(Game { path: path.to_path_buf(), title: pretty_title(&format!("{name}.dir")), platform: Platform::WiiU })
}

/// Ce que `title.tmd` dit d'un jeu Wii U : son numéro et ceux de ses fichiers `.app`.
struct Tmd {
    title_id: u64,
    contents: Vec<u32>,
}

impl Tmd {
    /// `None` si ce n'en est pas un de Wii U : la Wii et la 3DS ont aussi des `title.tmd`.
    fn read(path: &Path) -> Option<Tmd> {
        const CONTENTS: usize = 0xB04;
        const CONTENT: usize = 0x30;
        // Cemu n'accepte que ce nom
        if !path.file_name()?.eq_ignore_ascii_case("title.tmd") {
            return None;
        }
        let mut data = vec![];
        std::fs::File::open(path).ok()?.take(1 << 20).read_to_end(&mut data).ok()?;
        let title_id = u64::from_be_bytes(data.get(0x18C..0x194)?.try_into().ok()?);
        let count = u16::from_be_bytes(data.get(0x1DE..0x1E0)?.try_into().ok()?) as usize;
        let list = data.get(CONTENTS..CONTENTS + count * CONTENT)?;
        let contents = list.chunks_exact(CONTENT).map(|c| u32::from_be_bytes([c[0], c[1], c[2], c[3]])).collect();
        (title_id >> 48 == 5).then_some(Tmd { title_id, contents })
    }

    /// Mise à jour ou DLC.
    fn is_extra(&self) -> bool {
        matches!(self.title_id >> 32, 0x0005000E | 0x0005000C)
    }
}

/// Une image `.iso` peut être n'importe quel disque : ceux de la Wii U commencent par leur référence, « WUP- ».
fn is_wii_u_disc(path: &Path) -> bool {
    let mut start = [0; 4];
    let read = std::fs::File::open(path).and_then(|mut f| f.read_exact(&mut start));
    read.is_ok() && matches!(&start, b"WUP-" | b"WUX0")
}

/// Disque Wii ou GameCube, d'après sa marque.
fn is_wii_disc(path: &Path) -> bool {
    let mut start = [0; 0x20];
    let read = std::fs::File::open(path).and_then(|mut f| f.read_exact(&mut start));
    read.is_ok() && (start[0x18..0x1C] == [0x5D, 0x1C, 0x9E, 0xA3] || start[0x1C..] == [0xC2, 0x33, 0x9F, 0x3D])
}

/// Texte d'une balise simple, sur une seule ligne ; `None` si elle est vide.
fn xml(text: &str, tag: &str) -> Option<String> {
    let rest = &text[text.find(&format!("<{tag} ")).or_else(|| text.find(&format!("<{tag}>")))?..];
    let (_, rest) = rest.split_once('>')?;
    let (value, _) = rest.split_once("</")?;
    let value = [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&apos;", "'"), ("&amp;", "&")].iter().fold(value.to_string(), |v, (a, b)| v.replace(a, b));
    let value = value.split_whitespace().collect::<Vec<_>>().join(" ");
    (!value.is_empty()).then_some(value)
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

/// Ce que ReBoy a vu sans pouvoir s'en servir, pour le dire au joueur.
#[derive(Default)]
struct Ignored {
    archives: Vec<String>,
    wii: Vec<String>,
    no_tmd: Vec<String>,
    extras: Vec<String>,
    unreadable: Vec<String>,
}

impl Ignored {
    fn file(&mut self, path: &Path) {
        let name = || path.file_name().unwrap_or_default().to_string_lossy().into_owned();
        if ["zip", "7z", "rar"].iter().any(|x| has_ext(path, x)) {
            self.archives.push(name());
        } else if ["wbfs", "rvz"].iter().any(|x| has_ext(path, x)) || has_ext(path, "iso") && is_wii_disc(path) {
            self.wii.push(name());
        }
    }

    fn notes(mut self, games: &[Game]) -> Vec<String> {
        // Avec son jeu, une mise à jour n'a rien d'étonnant
        if games.iter().any(|g| g.platform == Platform::WiiU) {
            self.extras.clear();
        }
        let list = |mut names: Vec<String>, text: &str| {
            names.sort();
            names.dedup();
            let first = names.first()?;
            let more = match names.len() - 1 {
                0 => String::new(),
                1 => " et 1 autre".into(),
                n => format!(" et {n} autres"),
            };
            Some(format!("« {first} »{more} : {text}"))
        };
        [
            list(self.unreadable, "dossier introuvable ou illisible."),
            list(self.archives, "archive à extraire d'abord, ReBoy ne lit pas les jeux qui sont dedans."),
            list(self.no_tmd, "jeu Wii U incomplet, il manque le fichier title.tmd."),
            list(self.extras, "mise à jour ou DLC Wii U, il faut aussi le jeu lui-même."),
            list(self.wii, "jeu Wii ou GameCube, pas Wii U. ReBoy n'a pas ces consoles."),
        ]
        .into_iter()
        .flatten()
        .collect()
    }
}

/// Résultat d'une recherche : les jeux, et des phrases sur ce qui a été laissé de côté.
pub struct Found {
    pub games: Vec<Game>,
    pub notes: Vec<String>,
}

/// Tous les jeux des dossiers, quelle que soit leur console, et ceux ajoutés un par un.
pub fn scan(folders: &[PathBuf], files: &[PathBuf]) -> Found {
    let mut games: Vec<Game> = files.iter().filter(|f| f.is_file()).filter_map(|f| Game::from_path(f)).collect();
    let mut ignored = Ignored::default();
    for dir in folders {
        if std::fs::read_dir(dir).is_err() {
            ignored.unreadable.push(dir.display().to_string());
        }
        walk(dir, 0, &mut games, &mut ignored);
    }
    // Un dossier peut en contenir un autre de la liste
    let mut seen = std::collections::HashSet::new();
    games.retain(|g| seen.insert(g.path.clone()));
    games.sort_by_key(|g| (g.platform, g.label().to_lowercase()));
    let notes = ignored.notes(&games);
    Found { games, notes }
}

const MAX_DEPTH: u32 = 8;

fn walk(dir: &Path, depth: u32, out: &mut Vec<Game>, ignored: &mut Ignored) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    let entries: Vec<_> = entries.flatten().collect();
    // Jeu RPG Maker : ses milliers d'images et ses outils ne sont pas à parcourir
    if let Some(ini) = entries.iter().map(|e| e.path()).find(|p| is_rpg_maker(p)) {
        out.extend(Game::from_path(&ini));
        return;
    }
    // Jeu Wii U : son programme suffit, `content` a des milliers de fichiers
    let named = |n: &str| entries.iter().any(|e| e.file_name().eq_ignore_ascii_case(n) && e.path().is_dir());
    let wii_u = named("code") && (named("content") || named("meta"));
    // Jeu Wii U en fichiers `.app`, nommés par un numéro
    let app = |e: &std::fs::DirEntry| has_ext(&e.path(), "app") && e.path().file_stem().is_some_and(|s| s.len() == 8 && s.to_string_lossy().bytes().all(|b| b.is_ascii_hexdigit()));
    if entries.iter().any(app) && !entries.iter().any(|e| e.file_name().eq_ignore_ascii_case("title.tmd")) {
        ignored.no_tmd.push(dir.file_name().unwrap_or(dir.as_os_str()).to_string_lossy().into_owned());
    }
    for e in entries {
        if wii_u && !e.file_name().eq_ignore_ascii_case("code") {
            continue;
        }
        let path = e.path();
        let is_dir = match e.file_type() {
            Ok(t) if t.is_symlink() => path.is_dir(),
            Ok(t) => t.is_dir(),
            Err(_) => continue,
        };
        if !is_dir {
            match Game::from_path(&path) {
                Some(g) => out.push(g),
                None if Tmd::read(&path).is_some() => ignored.extras.push(dir.file_name().unwrap_or(dir.as_os_str()).to_string_lossy().into_owned()),
                None => ignored.file(&path),
            }
        } else if depth < MAX_DEPTH && !skipped(&e.file_name().to_string_lossy()) {
            walk(&path, depth + 1, out, ignored);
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
        let games = scan(std::slice::from_ref(&dir), &[]).games;
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(games.len(), 1);
        assert_eq!((games[0].platform, games[0].title.as_str()), (Platform::Rpgm, "Pokémon Z V2.12 - Français"));
        assert!(games[0].path.ends_with("Game.ini"));
    }

    #[test]
    fn wii_u_games() {
        let dir = std::env::temp_dir().join(format!("reboy-wiiu-{}", std::process::id()));
        let meta = |id: &str, name: &str| format!("<?xml version=\"1.0\"?><menu><title_id type=\"hexBinary\" length=\"8\">{id}</title_id><longname_fr type=\"string\"></longname_fr><longname_en type=\"string\">{name}</longname_en></menu>");
        for (f, text) in [
            ("Kart/code/Turbo.rpx", "x".into()),
            ("Kart/content/x.gba", "x".into()),
            ("Kart/meta/meta.xml", meta("0005000010101A00", "Tom &amp; Kart\n8")),
            ("Kart (update)/code/Turbo.rpx", "x".into()),
            ("Kart (update)/meta/meta.xml", meta("0005000E10101A00", "Tom &amp; Kart")),
            ("Zelda [EUR]/code/U-King.rpx", "x".into()),
            ("Zelda [EUR]/content/a", "x".into()),
            ("Splat (EUR) (v64).wua", "x".into()),
            ("petit.rpx", "x".into()),
        ] {
            let f = dir.join(f);
            std::fs::create_dir_all(f.parent().unwrap()).unwrap();
            std::fs::write(f, text).unwrap();
        }
        let games = scan(std::slice::from_ref(&dir), &[]).games;
        std::fs::remove_dir_all(&dir).unwrap();
        assert!(games.iter().all(|g| g.platform == Platform::WiiU));
        assert_eq!(games.iter().map(|g| g.title.as_str()).collect::<Vec<_>>(), ["petit", "Splat", "Tom & Kart 8", "Zelda"]);
    }

    #[test]
    fn wii_u_games_as_downloaded_by_the_console() {
        let dir = std::env::temp_dir().join(format!("reboy-nus-{}", std::process::id()));
        let tmd = |id: u64| {
            let mut t = vec![0; 0xB04 + 2 * 0x30];
            t[0x18C..0x194].copy_from_slice(&id.to_be_bytes());
            t[0x1DF] = 2;
            t[0xB04 + 0x30 + 3] = 0x1A;
            t
        };
        let wii = [&[0; 0x18][..], &[0x5D, 0x1C, 0x9E, 0xA3, 0, 0, 0, 0]].concat();
        for (f, data) in [
            ("Kart [Game] [0005000010101a00]/title.tmd", tmd(0x0005000010101A00)),
            ("Kart [Game] [0005000010101a00]/title.tik", b"x".to_vec()),
            ("Kart [Game] [0005000010101a00]/00000000.app", b"x".to_vec()),
            ("Kart [Game] [0005000010101a00]/0000001a.app", b"x".to_vec()),
            ("Kart [Update] [0005000e10101a00]/title.tmd", tmd(0x0005000E10101A00)),
            ("Kart [DLC] [0005000c10101a00]/title.tmd", tmd(0x0005000C10101A00)),
            ("Sans clé/title.tmd", tmd(0x0005000010101B00)),
            ("Coupé/TITLE.TMD", tmd(0x0005000010101C00)),
            ("Coupé/title.tik", b"x".to_vec()),
            ("Coupé/00000000.app", b"x".to_vec()),
            ("3DS/title.tmd", tmd(0x0004000000030800)),
            ("Abîmé/title.tmd", b"x".to_vec()),
            ("Sans tmd/0000001A.app", b"x".to_vec()),
            ("Disque.iso", b"WUP-P-ARDP".to_vec()),
            ("linux.iso", vec![0; 64]),
            ("Galaxy.iso", wii),
            ("Petit.wuhb", b"x".to_vec()),
            ("Zelda.zip", b"x".to_vec()),
            ("Mario.7z", b"x".to_vec()),
        ] {
            let f = dir.join(f);
            std::fs::create_dir_all(f.parent().unwrap()).unwrap();
            std::fs::write(f, data).unwrap();
        }
        let Found { games, notes } = scan(&[dir.clone(), dir.join("absent")], &[]);
        let alone = scan(&[dir.join("Kart [Update] [0005000e10101a00]")], &[]);
        let missing: Vec<_> = games.iter().filter_map(|g| Some((g.title.as_str(), g.missing()?))).collect();
        std::fs::remove_dir_all(&dir).unwrap();
        assert!(games.iter().all(|g| g.platform == Platform::WiiU));
        assert_eq!(games.iter().map(|g| g.title.as_str()).collect::<Vec<_>>(), ["Coupé", "Disque", "Kart", "Petit", "Sans clé"]);
        assert_eq!(missing.iter().map(|m| m.0).collect::<Vec<_>>(), ["Coupé", "Sans clé"]);
        assert!(missing[0].1.contains("0000001a.app") && missing[1].1.contains("title.tik"));
        assert_eq!(notes.len(), 4, "{notes:?}");
        assert!(notes[0].contains("absent") && notes[1].starts_with("« Mario.7z » et 1 autre") && notes[2].contains("Sans tmd") && notes[3].contains("Galaxy.iso"), "{notes:?}");
        assert!(alone.games.is_empty() && alone.notes[0].contains("mise à jour"));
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
        let games = scan(&[dir.join("NDS"), dir.clone()], &[dir.join("NDS/a.nds"), dir.join("absent.gba")]).games;
        std::fs::remove_dir_all(&dir).unwrap();
        let found: Vec<_> = games.iter().map(|g| (g.platform, g.title.as_str())).collect();
        assert_eq!(found, [(Platform::Gba, "c"), (Platform::Gbc, "b"), (Platform::Nds, "a"), (Platform::N3ds, "d")]);
    }
}
