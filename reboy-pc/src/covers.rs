//! Jaquettes : fichier du joueur s'il existe, sinon catalogue libretro-thumbnails, comme sur Android.
//! Rangées dans `covers/<console>/<titre>.png` ; le joueur peut y mettre ses propres images.

use crate::library::{strip_tags, without_number, Game};
use crate::platform::Platform;
use crate::saves::{safe_file_name, write_atomic};
use eframe::egui;
use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::time::Duration;

const BASE: &str = "https://thumbnails.libretro.com";
/// Le même catalogue sur GitHub, pour quand le site ne répond pas.
const GITHUB_API: &str = "https://api.github.com/repos/libretro-thumbnails";
const GITHUB_RAW: &str = "https://raw.githubusercontent.com/libretro-thumbnails";

pub struct Covers {
    root: PathBuf,
    ask: Sender<(Game, bool)>,
    /// Jaquette, et la même en gris et floue pour le fond de l'accueil.
    done: Receiver<(String, egui::ColorImage, egui::ColorImage)>,
    backdrops: HashMap<String, egui::TextureHandle>,
    cache: HashMap<String, Option<egui::TextureHandle>>,
}

impl Covers {
    pub fn new(root: &Path, ctx: &egui::Context) -> Covers {
        let (ask, jobs) = channel::<(Game, bool)>();
        let (send, done) = channel();
        let (root, ctx) = (root.join("covers"), ctx.clone());
        let dir = root.clone();
        std::thread::spawn(move || {
            let mut catalog = Catalog::new(&root);
            while let Ok((game, online)) = jobs.recv() {
                if let Some(img) = find(&root, &game, online, &mut catalog) {
                    if send.send((game.key(), blurred(&img), img)).is_err() {
                        return;
                    }
                    ctx.request_repaint();
                }
            }
        });
        Covers { root: dir, ask, done, backdrops: HashMap::new(), cache: HashMap::new() }
    }

    pub fn get(&mut self, ctx: &egui::Context, game: &Game, online: bool) -> Option<egui::TextureHandle> {
        for (key, blur, img) in self.done.try_iter() {
            self.backdrops.insert(key.clone(), ctx.load_texture(format!("fond:{key}"), blur, egui::TextureOptions::LINEAR));
            let t = ctx.load_texture(format!("cover:{key}"), img, egui::TextureOptions::LINEAR);
            self.cache.insert(key, Some(t));
        }
        let key = game.key();
        if let Some(t) = self.cache.get(&key) {
            return t.clone();
        }
        self.cache.insert(key, None);
        let _ = self.ask.send((game.clone(), online));
        None
    }
}

impl Covers {
    pub fn backdrop(&self, key: &str) -> Option<egui::TextureHandle> {
        self.backdrops.get(key).cloned()
    }

    /// Jaquette choisie par le joueur.
    pub fn set(&mut self, game: &Game, image: &Path) -> Result<(), String> {
        let img = image::ImageReader::open(image).and_then(|r| r.with_guessed_format()).map_err(|e| e.to_string())?;
        let img = img.decode().map_err(|e| e.to_string())?.thumbnail(1024, 1024);
        let mut png = std::io::Cursor::new(vec![]);
        img.to_rgba8().write_to(&mut png, image::ImageFormat::Png).map_err(|e| e.to_string())?;
        write_atomic(&cover_file(&self.root, game), &png.into_inner()).map_err(|e| e.to_string())?;
        self.cache.remove(&game.key());
        Ok(())
    }
}

fn cover_file(root: &Path, game: &Game) -> PathBuf {
    root.join(game.platform.id()).join(format!("{}.png", safe_file_name(&game.title)))
}

fn blurred(img: &egui::ColorImage) -> egui::ColorImage {
    let [w, h] = img.resolution();
    let gray = image::GrayImage::from_fn(w as u32, h as u32, |x, y| {
        let c = img.pixels()[y as usize * w + x as usize];
        image::Luma([(0.299 * c.r() as f32 + 0.587 * c.g() as f32 + 0.114 * c.b() as f32) as u8])
    });
    let small = image::imageops::thumbnail(&gray, 96, 96 * h.max(1) as u32 / w.max(1) as u32 + 1);
    let soft = image::imageops::blur(&small, 5.0);
    egui::ColorImage::from_gray([soft.width() as usize, soft.height() as usize], &soft)
}

/// Image réduite, prête à afficher.
pub fn load_image(path: &Path, max: u32) -> Option<egui::ColorImage> {
    let img = image::ImageReader::open(path).ok()?.with_guessed_format().ok()?.decode().ok()?;
    let img = if img.width().max(img.height()) > max { img.thumbnail(max, max) } else { img };
    let img = img.to_rgba8();
    Some(egui::ColorImage::from_rgba_unmultiplied([img.width() as usize, img.height() as usize], &img))
}

fn find(root: &Path, game: &Game, online: bool, catalog: &mut Catalog) -> Option<egui::ColorImage> {
    let file = cover_file(root, game);
    if let Some(img) = load_image(&file, 384) {
        return Some(img);
    }
    if game.platform == Platform::Rpgm {
        return title_screen(game.path.parent()?);
    }
    if !online {
        return None;
    }
    // Le programme d'un jeu Wii U a un nom de code (« U-King.rpx »)
    let rpx = game.path.extension().is_some_and(|e| e.eq_ignore_ascii_case("rpx"));
    let stem = if rpx { game.title.clone() } else { game.path.file_stem()?.to_string_lossy().into_owned() };
    for system in systems(game) {
        let Some(name) = catalog.names(system).and_then(|l| best_match(&[&stem, &game.title], l)) else { continue };
        let urls = [
            format!("{BASE}/{}/Named_Boxarts/{}.png", encode(system), encode(&name)),
            format!("{GITHUB_RAW}/{}/master/Named_Boxarts/{}.png", repo(system), encode(&name)),
        ];
        // Une page d'erreur ou un lien n'est pas une image
        if let Some(bytes) = urls.iter().filter_map(|u| download(u)).find(|b| image::load_from_memory(b).is_ok()) {
            write_atomic(&file, &bytes).ok()?;
            return load_image(&file, 384);
        }
    }
    None
}

/// Fan games : pas de catalogue de jaquettes, l'écran titre du jeu en tient lieu.
fn title_screen(game: &Path) -> Option<egui::ColorImage> {
    let mut files: Vec<PathBuf> = ["Graphics/Titles", "Graphics/Titles1"].iter().filter_map(|d| std::fs::read_dir(game.join(d)).ok()).flatten().flatten().map(|e| e.path()).collect();
    // Les fonds plutôt que les textes et les petits éléments posés dessus
    files.sort_by_key(|f| std::cmp::Reverse(std::fs::metadata(f).map_or(0, |m| m.len())));
    files.iter().take(8).filter_map(|f| load_image(f, 384)).find(|i| i.resolution()[0] >= 256 && i.resolution()[1] >= 192)
}

fn systems(game: &Game) -> &'static [&'static str] {
    let gb = game.path.extension().is_some_and(|e| e.eq_ignore_ascii_case("gb"));
    match game.platform {
        Platform::Gba => &["Nintendo - Game Boy Advance"],
        Platform::Nds => &["Nintendo - Nintendo DS"],
        Platform::N3ds => &["Nintendo - Nintendo 3DS"],
        Platform::Rpgm => &[],
        Platform::WiiU => &["Nintendo - Wii U"],
        Platform::N64 => &["Nintendo - Nintendo 64"],
        Platform::Gbc if gb => &["Nintendo - Game Boy", "Nintendo - Game Boy Color"],
        Platform::Gbc => &["Nintendo - Game Boy Color", "Nintendo - Game Boy"],
    }
}

/// Liste des jaquettes d'une console, gardée 30 jours sur le disque.
struct Catalog {
    dir: PathBuf,
    lists: HashMap<&'static str, Option<Vec<String>>>,
}

impl Catalog {
    fn new(dir: &Path) -> Catalog {
        Catalog { dir: dir.to_path_buf(), lists: HashMap::new() }
    }

    fn names(&mut self, system: &'static str) -> Option<&Vec<String>> {
        let file = self.dir.join(format!("{system}.txt"));
        self.lists
            .entry(system)
            .or_insert_with(|| {
                let read = || std::fs::read_to_string(&file).ok().map(|t| t.lines().map(str::to_string).collect::<Vec<_>>());
                let age = std::fs::metadata(&file).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok());
                if age.is_some_and(|a| a < Duration::from_secs(30 * 24 * 3600)) {
                    return read();
                }
                let html = download(&format!("{BASE}/{}/Named_Boxarts/", encode(system)));
                let names = html.map(|h| parse_index(&String::from_utf8_lossy(&h))).filter(|n| !n.is_empty()).or_else(|| github_names(system));
                match names {
                    Some(n) => {
                        let _ = write_atomic(&file, n.join("\n").as_bytes());
                        Some(n)
                    }
                    None => read(),
                }
            })
            .as_ref()
    }
}

fn repo(system: &str) -> String {
    system.replace(' ', "_")
}

fn github_names(system: &str) -> Option<Vec<String>> {
    let tree = |id: &str| -> Option<serde_json::Value> { serde_json::from_slice(&download(&format!("{GITHUB_API}/{}/git/trees/{id}", repo(system)))?).ok() };
    let root = tree("master")?;
    let folder = root["tree"].as_array()?.iter().find(|e| e["path"] == "Named_Boxarts")?["sha"].as_str()?;
    Some(parse_tree(&tree(folder)?)).filter(|n| !n.is_empty())
}

/// Images d'un dossier GitHub, sans les liens vers une autre image (mode 120000).
fn parse_tree(tree: &serde_json::Value) -> Vec<String> {
    let files = tree["tree"].as_array().into_iter().flatten().filter(|e| e["mode"] != "120000");
    files.filter_map(|e| Some(e["path"].as_str()?.strip_suffix(".png")?.to_string())).collect()
}

fn parse_index(html: &str) -> Vec<String> {
    html.split("href=\"")
        .skip(1)
        .filter_map(|s| s.split('"').next()?.strip_suffix(".png"))
        .map(|s| decode(s.rsplit('/').next().unwrap_or(s)))
        .collect()
}

fn download(url: &str) -> Option<Vec<u8>> {
    let agent: ureq::Agent = ureq::Agent::config_builder().timeout_global(Some(Duration::from_secs(20))).user_agent("ReBoy").build().into();
    let mut res = agent.get(url).call().inspect_err(|e| eprintln!("Jaquettes : {url} : {e}")).ok()?;
    let mut out = Vec::new();
    res.body_mut().as_reader().take(32 << 20).read_to_end(&mut out).ok()?;
    Some(out)
}

fn encode(s: &str) -> String {
    s.bytes().map(|b| if b.is_ascii_alphanumeric() || b"-_.~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect()
}

fn decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::new();
    let mut i = 0;
    while i < b.len() {
        let hex = (b[i] == b'%').then(|| b.get(i + 1..i + 3)).flatten().and_then(|h| u8::from_str_radix(std::str::from_utf8(h).ok()?, 16).ok());
        match hex {
            Some(v) => {
                out.push(v);
                i += 3;
            }
            None => {
                out.push(b[i]);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).replace("&amp;", "&")
}

/// Titre réduit à ses lettres et chiffres, sans accents ni mentions entre parenthèses.
fn simple_key(s: &str) -> String {
    let mut out = String::new();
    for c in strip_tags(without_number(s)).to_lowercase().chars() {
        match c {
            'à' | 'â' | 'ä' | 'á' | 'ã' | 'å' => out.push('a'),
            'é' | 'è' | 'ê' | 'ë' => out.push('e'),
            'î' | 'ï' | 'í' | 'ì' => out.push('i'),
            'ô' | 'ö' | 'ó' | 'ò' | 'õ' => out.push('o'),
            'ù' | 'û' | 'ü' | 'ú' => out.push('u'),
            'ç' => out.push('c'),
            'ñ' => out.push('n'),
            '&' => out.push_str("and"),
            c if c.is_ascii_alphanumeric() => out.push(c),
            _ => {}
        }
    }
    out
}

fn best_match(names: &[&str], listing: &[String]) -> Option<String> {
    let keyed: Vec<(String, &String)> = listing.iter().map(|l| (simple_key(l), l)).collect();
    for k in names.iter().map(|n| simple_key(n)).filter(|k| !k.is_empty()) {
        let hits: Vec<&String> = keyed.iter().filter(|(l, _)| *l == k).map(|(_, l)| *l).collect();
        if !hits.is_empty() {
            return prefer_region(&hits);
        }
    }
    for k in names.iter().map(|n| simple_key(n)).filter(|k| k.len() >= 6) {
        let mut hits: Vec<_> = keyed.iter().filter(|(l, _)| l.starts_with(&k) || (l.len() >= 6 && k.starts_with(l.as_str()))).collect();
        hits.sort_by_key(|(l, _)| l.len().abs_diff(k.len()));
        let hits: Vec<&String> = hits.into_iter().take(6).map(|(_, l)| *l).collect();
        if !hits.is_empty() {
            return prefer_region(&hits);
        }
    }
    None
}

fn prefer_region(c: &[&String]) -> Option<String> {
    let score = |s: &str| {
        let region = ["France", "Europe", "USA", "World"].iter().position(|r| s.contains(r)).unwrap_or(4) * 10;
        region + if ["Beta", "Proto", "Demo"].iter().any(|t| s.contains(t)) { 5 } else { 0 }
    };
    c.iter().min_by_key(|s| score(s)).map(|s| s.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matching() {
        let l: Vec<String> = ["Pokemon - Emerald Version (USA, Europe)", "Mario Kart DS (USA)", "Mario Kart DS (Europe)", "Mario Party DS (USA)"].map(String::from).into();
        assert_eq!(best_match(&["Pokémon Emerald"], &l).unwrap(), "Pokemon - Emerald Version (USA, Europe)");
        assert_eq!(best_match(&["Mario Kart DS (F)"], &l).unwrap(), "Mario Kart DS (Europe)");
        assert_eq!(best_match(&["Tetris"], &l), None);
        let l = vec!["Pokemon - Version Blanche 2 (France) (NDSi Enhanced)".to_string(), "Pokemon - Version Platine (France)".to_string()];
        assert_eq!(best_match(&["6108 - Pokemon Version Blanche 2 (F) (frieNDS)"], &l).as_ref(), Some(&l[0]));
        assert_eq!(best_match(&["3784 - Pokemon - Version Platine (FR)(EXiMiUS)"], &l).as_ref(), Some(&l[1]));
    }

    #[test]
    fn github_listing_skips_links() {
        let t = serde_json::json!({"tree": [
            {"path": "Pokemon - Version Platine (France).png", "mode": "100644"},
            {"path": "Pokemon Version Platine (Europe).png", "mode": "120000"},
            {"path": "README.md", "mode": "100644"},
        ]});
        assert_eq!(parse_tree(&t), ["Pokemon - Version Platine (France)"]);
        assert_eq!(repo("Nintendo - Nintendo DS"), "Nintendo_-_Nintendo_DS");
    }

    /// Vrai téléchargement : `cargo test -- --ignored`.
    #[test]
    #[ignore]
    fn github_really_works() {
        let names = github_names("Nintendo - Nintendo DS").expect("liste");
        let name = best_match(&["3784 - Pokemon - Version Platine (FR)(EXiMiUS)"], &names).unwrap();
        let img = download(&format!("{GITHUB_RAW}/{}/master/Named_Boxarts/{}.png", repo("Nintendo - Nintendo DS"), encode(&name))).expect("image");
        assert!(image::load_from_memory(&img).is_ok(), "{name}");
    }

    #[test]
    fn index_page() {
        let n = parse_index(r#"<a href="../">..</a><a href="Mario%20%26%20Co%20%28USA%29.png">x</a>"#);
        assert_eq!(n, ["Mario & Co (USA)"]);
        assert_eq!(encode("A b(é)"), "A%20b%28%C3%A9%29");
    }
}
