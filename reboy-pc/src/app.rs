//! Fenêtre de ReBoy : paramètres, jeu et menu en jeu. L'accueil est dans `home`.

mod home;
mod keys;

use crate::bench;
use crate::audio::Audio;
use crate::cast::Cast;
use crate::covers::Covers;
use crate::input::{self, Input};
use crate::library::{self, Game};
use crate::libretro;
use crate::n3ds;
use crate::pad;
use crate::platform::{Button, Platform};
use crate::saves::SavePaths;
use crate::session::{self, Command, Session, SLOTS};
use crate::settings::{ControlSet, Filter, NdsLayout, Scale, Settings, TextureFilter, WiiUScreen, N3DS_LANGUAGES, N3DS_REGIONS};
use crate::sync::{Event, SaveSync};
use crate::ui::{self as w, BLACK, LINE, MUTED, SURFACE, SURFACE_HIGH, WHITE};
use crate::video::{self, Part, Renderer};
use eframe::egui::{self, pos2, vec2, Align, Align2, Color32, FontId, Key, Layout, Rect, RichText, Sense, Stroke, Ui};
use eframe::{egui_glow, glow};
use home::{Home, Overlay};
use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{channel, Receiver, TryRecvError};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

pub enum Start {
    Home,
    Game(PathBuf),
    /// Lance chaque jeu à la suite et enregistre son image.
    Shots { shots: VecDeque<(PathBuf, PathBuf)>, frames: u64 },
}

struct Shot {
    out: PathBuf,
    frames: u64,
    asked: bool,
    /// Images intermédiaires déjà prises pendant une mesure (bench.rs).
    part: u64,
    next: VecDeque<(PathBuf, PathBuf)>,
}

#[derive(Clone, Copy, PartialEq)]
enum Tab {
    Games,
    Look,
    Profiles,
    Controls,
    Phone,
    General,
    Console(Platform),
}

#[derive(PartialEq)]
enum View {
    Home,
    Library,
    Settings(Tab),
    Game,
    /// Jeu ou interface du téléphone, diffusé ici.
    Cast,
}

#[derive(Clone, Copy, PartialEq)]
enum MenuPage {
    Main,
    Settings,
    Controls,
}

#[derive(PartialEq)]
enum Waiting {
    Key(Button),
    Pad(Button),
}

/// Ce que le dessin OpenGL partage avec l'interface.
struct Stage {
    session: Option<Session>,
    renderer: Renderer,
    /// La partie sera fermée au prochain dessin, quand le contexte OpenGL est actif.
    closing: bool,
    notices: Vec<String>,
}

// Sûr : egui exige `Send` pour ses fonctions de dessin, mais eframe (glow) les appelle toujours sur
// le fil de la fenêtre, le seul à toucher à `Stage`.
unsafe impl Send for Stage {}

pub struct App {
    root: PathBuf,
    ctx: egui::Context,
    settings: Settings,
    games: Vec<Game>,
    /// Recherche des jeux en cours, dans son propre fil.
    scan: Option<Receiver<library::Found>>,
    /// Ce que la dernière recherche a laissé de côté, et pourquoi.
    scan_notes: Vec<String>,
    /// Copie d'une carte SD 3DS en cours ; donne le message de fin.
    importing: Option<Receiver<String>>,
    /// Le joueur a demandé la recherche : on lui dit ce qu'elle donne.
    announce_scan: bool,
    scanned_once: bool,
    home: Home,
    /// Jeu demandé pendant que le précédent se ferme.
    pending: Option<Game>,
    /// Images d'annonce encore à montrer avant de lancer `pending`, dont le chargement fige la fenêtre.
    announce: u8,
    /// Images par seconde : dernière mesure, compteur à ce moment, résultat.
    fps: (Instant, u64, u64),
    covers: Covers,
    input: Input,
    view: View,
    stage: Arc<Mutex<Stage>>,
    menu: Option<MenuPage>,
    slot: usize,
    thumbs: Vec<Option<egui::TextureHandle>>,
    turbo: bool,
    /// RPG Maker : le clavier sert à écrire, choisi à la main dans le menu.
    typing: bool,
    /// Texte du téléphone pas encore donné au jeu, et depuis quand sa première lettre est enfoncée.
    typed: std::collections::VecDeque<char>,
    typed_at: Option<Instant>,
    waiting: Option<Waiting>,
    /// Consoles dont l'écran « Touches » montre les touches.
    control_set: ControlSet,
    /// Wii U : l'autre écran que celui des réglages (GamePad au lieu de la télé, ou l'inverse).
    other_screen: bool,
    toasts: Vec<(String, Instant)>,
    error: Option<String>,
    started: Instant,
    shot: Option<Shot>,
    failed: Arc<AtomicBool>,
    focus_first: bool,
    sync: SaveSync,
    /// Touches reçues du téléphone pour cette image.
    phone: pad::Pad,
    cast: Cast,
    cast_frame: Arc<Mutex<libretro::Frame>>,
    cast_audio: Option<Audio>,
    /// Le joueur sait déjà que son téléphone attend la fin de la partie.
    cast_told: bool,
    /// Doigt posé sur les menus depuis le téléphone.
    phone_finger: Option<egui::Pos2>,
    window_sent: Instant,
    kept_awake: Option<Instant>,
}

fn lock(s: &Mutex<Stage>) -> MutexGuard<'_, Stage> {
    s.lock().unwrap_or_else(|e| e.into_inner())
}

impl App {
    pub fn new(cc: &eframe::CreationContext, root: PathBuf, settings: Settings, start: Start, failed: Arc<AtomicBool>) -> Result<App, String> {
        w::apply_style(&cc.egui_ctx);
        let gl = cc.gl.as_ref().ok_or("OpenGL absent")?;
        let renderer = Renderer::new(gl)?;
        {
            use glow::HasContext;
            let v = gl.version();
            if !v.is_embedded {
                if let Some(loader) = &cc.get_proc_address {
                    libretro::set_gl(libretro::GlInfo { loader: loader.clone(), version: (v.major, v.minor) });
                }
            }
        }
        for d in ["saves", "states", "screenshots", "covers"] {
            for p in Platform::ALL {
                let dir = if d == "screenshots" { root.join(d) } else { root.join(d).join(p.id()) };
                if let Err(e) = std::fs::create_dir_all(&dir) {
                    eprintln!("{} : {e}", dir.display());
                }
            }
        }
        let ctx = cc.egui_ctx.clone();
        let sync = SaveSync::new(&root, move || ctx.request_repaint());
        // Tests automatiques : code d'association connu d'avance (scripts/pad-test.sh)
        if let Ok(code) = std::env::var("REBOY_TEST_CODE") {
            sync.pair_with(code);
        }
        let cast_ctx = cc.egui_ctx.clone();
        let mut app = App {
            games: vec![],
            scan: None,
            scan_notes: vec![],
            importing: None,
            announce_scan: false,
            scanned_once: false,
            home: Home::new(matches!(start, Start::Home) && std::env::var_os("REBOY_NO_INTRO").is_none()),
            pending: None,
            announce: 0,
            fps: (Instant::now(), 0, 0),
            covers: Covers::new(&root, &cc.egui_ctx),
            input: Input::new(),
            view: View::Home,
            stage: Arc::new(Mutex::new(Stage { session: None, renderer, closing: false, notices: vec![] })),
            menu: None,
            slot: 0,
            thumbs: vec![],
            turbo: false,
            typing: false,
            typed: Default::default(),
            typed_at: None,
            waiting: None,
            control_set: ControlSet::default(),
            other_screen: false,
            toasts: vec![],
            error: None,
            started: Instant::now(),
            shot: None,
            failed,
            focus_first: true,
            sync,
            phone: Default::default(),
            cast: Cast::new(move || cast_ctx.request_repaint()),
            cast_frame: Default::default(),
            cast_audio: None,
            cast_told: false,
            phone_finger: None,
            window_sent: Instant::now(),
            kept_awake: None,
            ctx: cc.egui_ctx.clone(),
            root,
            settings,
        };
        app.find_profiles();
        app.rescan();
        if app.settings.receive_cast && matches!(start, Start::Home) {
            app.cast.enable(true);
        }
        match start {
            Start::Home => {}
            Start::Game(p) => app.play_path(&p),
            Start::Shots { mut shots, frames } => {
                if let Some((game, out)) = shots.pop_front() {
                    app.shot = Some(Shot { out, frames, asked: false, part: 0, next: shots });
                    app.play_path(&game);
                }
            }
        }
        Ok(app)
    }

    fn play_path(&mut self, path: &Path) {
        match Game::from_path(path) {
            Some(g) => self.play(&g),
            None => self.error = Some(format!("ReBoy ne connaît pas ce type de fichier : {}", path.display())),
        }
    }

    fn play(&mut self, game: &Game) {
        if let Some(why) = game.missing() {
            self.error = Some(why);
            return;
        }
        let paths = SavePaths::new(&self.root, game, &self.settings.profile);
        if self.shot.is_none() && paths.saved_at().is_none() {
            let names = paths.other_profiles(game, &self.settings.profile);
            if !names.is_empty() {
                self.view = View::Home;
                self.home.overlay = Some(Overlay::AskProfile(game.clone(), names));
                self.focus_first = true;
                return;
            }
        }
        if game.platform.in_place() {
            self.pending = Some(game.clone());
            self.announce = 15;
            return;
        }
        self.start(game);
    }

    fn start(&mut self, game: &Game) {
        let mut stage = lock(&self.stage);
        if stage.session.is_some() {
            // Le jeu précédent se ferme au prochain dessin : celui-ci suivra
            stage.closing = true;
            drop(stage);
            self.pending = Some(game.clone());
            return;
        }
        // Dès maintenant, le téléphone ne peut plus remplacer cette sauvegarde
        self.sync.set_running(Some(&SavePaths::new(&self.root, game, &self.settings.profile).sav()));
        match Session::start(&self.root, game, &self.settings) {
            Ok(s) => {
                stage.session = Some(s);
                stage.closing = false;
                drop(stage);
                self.view = View::Game;
                self.home.overlay = None;
                self.home.intro = None;
                self.fps = (Instant::now(), 0, 0);
                self.menu = None;
                self.turbo = false;
                self.typing = false;
                self.other_screen = false;
                self.typed.clear();
                self.typed_at = None;
                if game.platform == Platform::N3ds {
                    self.toasts.push(("Pour voir les touches : Échap, puis Touches".into(), Instant::now()));
                }
                self.slot = 0;
                self.started = Instant::now();
                let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs());
                self.settings.games.entry(game.key()).or_default().last_played = now;
                self.settings.save(&self.root);
            }
            Err(e) => {
                drop(stage);
                self.error = Some(e);
            }
        }
    }

    fn quit_game(&mut self) {
        let mut stage = lock(&self.stage);
        if let Some(s) = &stage.session {
            let key = s.game.key();
            stage.closing = true;
            self.settings.games.entry(key).or_default().play_seconds += self.started.elapsed().as_secs();
        }
        drop(stage);
        self.settings.save(&self.root);
        self.go(View::Home);
        self.home.reset();
        self.menu = None;
    }

    fn command(&mut self, c: Command) {
        if let Some(s) = &mut lock(&self.stage).session {
            s.commands.push(c);
        }
    }

    fn open_menu(&mut self, ctx: &egui::Context) {
        self.menu = Some(MenuPage::Main);
        self.focus_first = true;
        self.refresh_thumbs(ctx);
    }

    fn refresh_thumbs(&mut self, ctx: &egui::Context) {
        let Some(paths) = lock(&self.stage).session.as_ref().map(|s| s.paths.clone()) else { return };
        self.thumbs = (0..SLOTS)
            .map(|i| Some(ctx.load_texture(format!("slot{i}"), crate::covers::load_image(&paths.thumb(i), 256)?, egui::TextureOptions::LINEAR)))
            .collect();
    }

    /// Un réglage a changé : on l'enregistre et le jeu en cours le prend tout de suite.
    fn changed(&mut self) {
        self.settings.save(&self.root);
        if let Some(s) = &mut lock(&self.stage).session {
            s.apply(&self.settings);
        }
    }

    // ---------- Jeux ----------

    /// Relit les dossiers sans bloquer la fenêtre.
    fn rescan(&mut self) {
        if self.scan.is_some() {
            return;
        }
        let (send, found) = channel();
        let (folders, files, ctx) = (self.settings.folders.clone(), self.settings.files.clone(), self.ctx.clone());
        std::thread::spawn(move || {
            let _ = send.send(library::scan(&folders, &files));
            ctx.request_repaint();
        });
        self.scan = Some(found);
    }

    fn scan_result(&mut self) {
        let Some(found) = &self.scan else { return };
        let library::Found { games, notes } = match found.try_recv() {
            Ok(f) => f,
            Err(TryRecvError::Empty) => return,
            Err(TryRecvError::Disconnected) => {
                self.scan = None;
                return;
            }
        };
        self.scan = None;
        let new: Vec<&Game> = games.iter().filter(|g| !self.games.iter().any(|x| x.path == g.path)).collect();
        let text = match &new[..] {
            [g] if self.scanned_once => Some(format!("Nouveau jeu : {}", g.label())),
            [_, _, ..] if self.scanned_once => Some(format!("{} nouveaux jeux", new.len())),
            _ if self.announce_scan => Some(match games.len() {
                0 => "Aucun jeu trouvé".into(),
                1 => "1 jeu trouvé".into(),
                n => format!("{n} jeux trouvés"),
            }),
            _ => None,
        };
        let more = if self.announce_scan && !notes.is_empty() { ". Des fichiers n'ont pas pu servir : voir Paramètres > Jeux" } else { "" };
        self.toasts.extend(text.map(|t| (t + more, Instant::now())));
        self.scan_notes = notes;
        self.scanned_once = true;
        self.announce_scan = false;
        self.games = games;
    }

    /// Les dossiers ont changé, peut-être pendant une recherche : elle repart de zéro.
    fn folders_changed(&mut self) {
        self.settings.save(&self.root);
        self.scan = None;
        self.announce_scan = true;
        self.rescan();
    }

    fn pick_folder(&mut self) {
        if let Some(dir) = rfd::FileDialog::new().set_title("Dossier des jeux GBA, GBC, NDS, 3DS, N64, RPG Maker et Wii U").pick_folder() {
            self.settings.add_folder(dir);
            self.folders_changed();
        }
    }

    fn add_file(&mut self, f: PathBuf) {
        if !self.settings.files.contains(&f) && !self.games.iter().any(|g| g.path == f) {
            self.settings.files.push(f);
            self.folders_changed();
        }
    }

    /// Reprend les sauvegardes 3DS du téléphone, d'Azahar ou de Citra, sans bloquer la fenêtre : il peut y avoir des Go.
    fn import_sdmc(&mut self) {
        let Some(from) = rfd::FileDialog::new().set_title("Dossier « sdmc » d'Azahar, de Citra ou du téléphone").pick_folder() else { return };
        let (send, done) = channel();
        let (root, ctx) = (self.root.clone(), self.ctx.clone());
        std::thread::spawn(move || {
            let _ = send.send(match crate::n3ds::import_sdmc(&root, &from) {
                Ok(n) => format!("Carte SD 3DS reprise : {n} fichiers. Les anciens fichiers différents sont gardés en .bak"),
                Err(e) => format!("Import impossible : {e}"),
            });
            ctx.request_repaint();
        });
        self.importing = Some(done);
        self.toasts.push(("Copie de la carte SD 3DS…".into(), Instant::now()));
    }

    fn toggle_fullscreen(&mut self, ctx: &egui::Context) {
        self.settings.fullscreen = !self.settings.fullscreen;
        ctx.send_viewport_cmd(egui::ViewportCommand::Fullscreen(self.settings.fullscreen));
        self.settings.save(&self.root);
    }

    // ---------- Paramètres ----------

    fn settings_view(&mut self, ui: &mut Ui, tab: Tab) {
        ui.horizontal(|ui| {
            if w::logo(ui, 38.0).on_hover_text("Accueil").clicked() {
                self.go(View::Home);
            }
            ui.add_space(6.0);
            ui.label(RichText::new("Paramètres").size(22.0).color(WHITE));
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let r = ui.button("Retour");
                w::focus_ring(ui, &r);
                if r.clicked() {
                    self.go(View::Home);
                }
            });
        });
        ui.add_space(14.0);
        ui.horizontal_wrapped(|ui| {
            let tabs = [(Tab::Games, "Jeux"), (Tab::Look, "Fonds et apparence"), (Tab::Profiles, "Profils"), (Tab::Controls, "Touches"), (Tab::Phone, "Téléphone"), (Tab::General, "Général")]
                .into_iter()
                .chain(Platform::ALL.map(|p| (Tab::Console(p), p.name())));
            for (t, name) in tabs {
                let on = t == tab;
                let r = ui.add(egui::Button::new(RichText::new(name).color(if on { BLACK } else { WHITE })).fill(if on { WHITE } else { SURFACE_HIGH }));
                w::focus_ring(ui, &r);
                if on && std::mem::take(&mut self.focus_first) {
                    r.request_focus();
                }
                if r.clicked() {
                    self.view = View::Settings(t);
                    self.waiting = None;
                }
            }
        });
        ui.add_space(10.0);
        egui::ScrollArea::vertical().id_salt("reglages").auto_shrink(false).show(ui, |ui| match tab {
            Tab::Games => self.games_tab(ui),
            Tab::Look => self.look_tab(ui),
            Tab::Profiles => self.profiles_tab(ui),
            Tab::General => self.general_tab(ui),
            Tab::Controls => self.controls_tab(ui, None),
            Tab::Phone => self.phone_tab(ui),
            Tab::Console(p) => {
                if self.console_settings(ui, p) {
                    self.changed();
                }
            }
        });
    }

    fn general_tab(&mut self, ui: &mut Ui) {
        let mut changed = false;
        changed |= w::slider(ui, "Volume", &mut self.settings.volume, 0..=100, " %");
        changed |= w::slider(ui, "Avance rapide", &mut self.settings.fast_forward, 2..=8, "×");
        changed |= w::toggle(ui, "Son coupé", &mut self.settings.muted);
        w::row(ui, "Dossier ReBoy", |ui| {
            ui.label(RichText::new(self.root.display().to_string()).font(w::mono(13.0)));
            let r = ui.button("Ouvrir");
            w::focus_ring(ui, &r);
            if r.clicked() {
                open_folder(&self.root);
            }
        });
        ui.label(RichText::new("Il contient les sauvegardes, les captures et les jaquettes.").small().color(MUTED));
        ui.add_space(12.0);
        for p in Platform::ALL {
            let name = session::find_core(p).and_then(|f| Some(f.file_stem()?.to_string_lossy().replace("_libretro", "")));
            w::row(ui, &format!("Moteur {}", p.name()), |ui| ui.label(name.unwrap_or_else(|| "absent".into())));
        }
        ui.label(RichText::new(format!("ReBoy PC {} · logiciel libre, GPL-3.0", env!("CARGO_PKG_VERSION"))).small().color(MUTED));
        if changed {
            self.changed();
        }
    }

    /// Sauvegardes partagées avec le téléphone.
    fn phone_tab(&mut self, ui: &mut Ui) {
        ui.label("Une fois associé, le téléphone partage ses sauvegardes GBA, GBC, NDS, N64 et RPG Maker avec ce PC, et peut servir de manette et de clavier (mode ReboyRemote). Les sauvegardes 3DS se reprennent depuis la fiche d'un jeu.");
        ui.label(RichText::new("Les deux doivent être sur le même réseau. Pour les sauvegardes, le jeu doit avoir le même nom de fichier et de profil des deux côtés.").small().color(MUTED));
        ui.add_space(12.0);
        if let Some((code, left)) = self.sync.pairing() {
            ui.label("Sur le téléphone : Paramètres, Sauvegardes, « Associer un PC », puis tape ce code :");
            ui.label(RichText::new(format!("{} {}", &code[..3], &code[3..])).font(w::mono(54.0)).color(WHITE));
            let s = left.as_secs();
            ui.label(RichText::new(format!("Encore valable {} min {:02} s", s / 60, s % 60)).small().color(MUTED));
            if cfg!(windows) {
                ui.label(RichText::new("Si Windows demande l'autorisation d'utiliser le réseau, choisis « Autoriser ».").small().color(MUTED));
            }
            let r = ui.button("Annuler");
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.sync.stop_pairing();
            }
            ui.ctx().request_repaint_after(Duration::from_millis(500));
        } else if w::primary(ui, "Associer un téléphone").clicked() {
            self.sync.start_pairing();
        }
        if let Some(e) = self.sync.error() {
            ui.label(RichText::new(e).color(WHITE));
        }
        ui.add_space(16.0);
        if w::toggle(ui, "Écran tactile sur le téléphone (NDS, 3DS, Wii U)", &mut self.settings.phone_screen) {
            self.changed();
        }
        let pad = self.sync.pad().connected();
        ui.label(RichText::new(match &pad {
            Some(n) => format!("{n} sert de manette en ce moment."),
            None => "Pour jouer aux jeux de ce PC sur le téléphone, avec l'image et le son, ou l'utiliser comme manette, ouvre « Mode ReboyRemote » dans ReBoy sur le téléphone.".into(),
        }).small().color(MUTED));
        ui.add_space(16.0);
        if w::toggle(ui, "Recevoir les jeux de mon téléphone", &mut self.settings.receive_cast) {
            self.cast.enable(self.settings.receive_cast);
            self.changed();
        }
        ui.label(RichText::new(match &self.cast.error {
            Some(e) => e.clone(),
            None if self.settings.receive_cast => "Prêt. Sur le téléphone : Paramètres, « Diffusion sur le PC », puis choisis ce PC. Pour un seul jeu : menu du jeu, « Diffuser ce jeu sur le PC ».".into(),
            None => "Le téléphone fait tourner le jeu, ce PC l'affiche avec tes filtres, joue le son et prête son clavier ou sa manette. Remplace l'ancien logiciel ReBoy Remote.".into(),
        }).small().color(MUTED));
        if let Some(e) = self.cast.bluetooth_problem() {
            ui.label(RichText::new(e).small().color(MUTED));
        }
        ui.add_space(12.0);
        for p in self.sync.phones() {
            w::row(ui, &p.name, |ui| {
                ui.label(RichText::new(match p.seen.map(|t| t.as_secs()) {
                    None => "pas vu depuis l'ouverture de ReBoy".to_string(),
                    Some(s) if s < 60 => "synchronisé à l'instant".into(),
                    Some(s) => format!("synchronisé il y a {} min", s / 60),
                }).color(MUTED));
                let r = ui.button("Dissocier");
                w::focus_ring(ui, &r);
                if r.clicked() {
                    self.sync.forget(&p.id);
                }
            });
        }
    }

    fn sync_events(&mut self) {
        let mut received = vec![];
        for e in self.sync.events() {
            match e {
                Event::Paired(name) => self.toasts.push((format!("{name} est associé"), Instant::now())),
                Event::Received { game, from } => received.push((game, from)),
            }
        }
        let text = match &received[..] {
            [] => return,
            [(game, from)] => format!("Sauvegarde reçue de {from} : {game}"),
            [(_, from), ..] => format!("{} sauvegardes reçues de {from}", received.len()),
        };
        self.toasts.push((text, Instant::now()));
    }

    /// Toutes les touches, ou celles de la console du jeu en cours.
    fn controls_tab(&mut self, ui: &mut Ui, playing: Option<Platform>) {
        let pads = self.input.names();
        ui.label(RichText::new(if pads.is_empty() { "Aucune manette branchée. Xbox, PS4, PS5 et Switch Pro sont reconnues.".to_string() } else { format!("Manette : {}", pads.join(", ")) }).color(MUTED));
        match playing {
            Some(p) => self.control_set = ControlSet::of(p),
            None => {
                let sets = [(ControlSet::Shared, "GBA, GBC, NDS, 3DS, RPG Maker"), (ControlSet::N64, "N64"), (ControlSet::WiiU, "Wii U")];
                w::choice(ui, "Console", &mut self.control_set, &sets.map(|(s, name)| (s, name.to_string())));
                ui.add_space(6.0);
            }
        }
        let set = self.control_set;
        let (wii_u, n64) = (set == ControlSet::WiiU, set == ControlSet::N64);
        if wii_u {
            ui.label(RichText::new("Clique sur un bouton du GamePad pour changer sa touche.").color(MUTED));
            let waiting = if let Some(Waiting::Key(b)) = self.waiting { Some(b) } else { None };
            let width = ui.available_width().min(900.0);
            if let Some(b) = keys::game_pad(ui, &self.settings.controls_wiiu, width, waiting) {
                self.waiting = Some(Waiting::Key(b));
            }
            ui.add_space(12.0);
        }
        let controls = self.settings.controls_of(set);
        let n3ds = set == ControlSet::Shared && playing.is_none_or(|p| p == Platform::N3ds);
        let buttons: Vec<Button> = if wii_u {
            Button::WII_U.to_vec()
        } else if n64 {
            Button::N64.to_vec()
        } else {
            Button::ALL.into_iter().chain(Button::N3DS_ONLY.into_iter().filter(|_| n3ds)).collect()
        };
        egui::Grid::new("touches").num_columns(3).spacing(vec2(24.0, 8.0)).show(ui, |ui| {
            for t in ["Bouton", "Clavier", "Manette"] {
                ui.label(RichText::new(t).color(MUTED));
            }
            ui.end_row();
            for b in buttons {
                if b == Button::Zl && playing.is_none() && set == ControlSet::Shared {
                    ui.label(RichText::new("Seulement sur 3DS").color(MUTED));
                    ui.end_row();
                }
                ui.label(RichText::new(match set {
                    ControlSet::Shared => b.label(),
                    ControlSet::N64 => b.n64_label(),
                    ControlSet::WiiU => b.wii_u_label(),
                }).size(17.0).strong().color(WHITE));
                let keys = controls.keys.get(&b).map(|k| k.iter().map(|k| key_label(*k)).collect::<Vec<_>>().join(" ou ")).unwrap_or_default();
                let pad = controls.pad.get(&b).map(|n| input::pad_label(n).to_string()).unwrap_or_default();
                // Les sticks d'une manette sont ceux de la console : rien à choisir. Sur N64, C est quatre vrais boutons
                let stick = b as u32 >= if n64 { Button::LeftUp } else { Button::CUp } as u32;
                for (what, text) in [(Waiting::Key(b), keys), (Waiting::Pad(b), pad)] {
                    if stick && matches!(what, Waiting::Pad(_)) {
                        ui.label(RichText::new("Le stick de la manette").color(MUTED));
                        continue;
                    }
                    let waiting = self.waiting.as_ref() == Some(&what);
                    let r = ui.add_sized(vec2(190.0, 34.0), egui::Button::new(RichText::new(if waiting { "Appuie…".to_string() } else { text }).size(16.0).strong().color(WHITE)));
                    w::focus_ring(ui, &r);
                    if r.clicked() {
                        self.waiting = Some(what);
                    }
                }
                ui.end_row();
            }
        });
        if n3ds {
            ui.add_space(6.0);
            ui.label(RichText::new("3DS : les flèches et la croix déplacent aussi le Circle Pad, le stick gauche de la manette est le Circle Pad, et la souris touche l'écran du bas.").color(MUTED));
        }
        if n64 {
            ui.add_space(6.0);
            ui.label(RichText::new("Le stick droit de la manette fait aussi les quatre boutons C.").color(MUTED));
        }
        ui.add_space(8.0);
        let r = ui.button("Touches d'origine");
        w::focus_ring(ui, &r);
        if r.clicked() {
            *self.settings.controls_of_mut(set) = set.origin();
            self.changed();
        }
        ui.label(RichText::new("En jeu : Échap ou bouton central = menu, Tab ou RT = avance rapide (RT est ZR sur 3DS et Wii U), F5 = sauvegarde rapide, F8 = la charger, F12 = capture. Dans les jeux RPG Maker, les lettres gardent leur rôle d'origine : C ou Entrée valide, X annule. Sur Wii U : F6 passe de la télé au GamePad (à la manette, Select + clic du stick droit).").small().color(MUTED));
    }

    /// Une touche attendue par l'écran « Touches ».
    fn capture_binding(&mut self, ctx: &egui::Context) {
        let Some(waiting) = &self.waiting else { return };
        let key = ctx.input(|i| i.events.iter().find_map(|e| if let egui::Event::Key { key, pressed: true, .. } = e { Some(*key) } else { None }));
        if key == Some(Key::Escape) {
            self.waiting = None;
            return;
        }
        let controls = self.settings.controls_of_mut(self.control_set);
        match waiting {
            Waiting::Key(b) => {
                let Some(k) = key else { return };
                let keys = &mut controls.keys;
                keys.values_mut().for_each(|v| v.retain(|x| *x != k)); // une touche ne sert qu'à un bouton
                keys.insert(*b, vec![k]);
            }
            Waiting::Pad(b) => {
                let Some(n) = self.input.pressed.first().cloned() else { return };
                controls.pad.retain(|_, x| *x != n);
                controls.pad.insert(*b, n);
            }
        }
        self.waiting = None;
        self.changed();
    }

    fn games_tab(&mut self, ui: &mut Ui) {
        ui.label("ReBoy range tout seul chaque jeu dans sa console (.gba, .gb, .gbc, .nds, .3ds, .z64, .n64, .v64, .wua, .wux, .wud, .iso, .wuhb, title.tmd), même dans les sous-dossiers.");
        ui.label(RichText::new("La liste se met à jour quand tu reviens sur ReBoy. Tu peux aussi glisser un jeu ou un dossier dans la fenêtre.").small().color(MUTED));
        ui.add_space(8.0);
        ui.horizontal_wrapped(|ui| {
            for (i, text) in ["Ajouter un dossier", "Ajouter un jeu", "Actualiser"].into_iter().enumerate() {
                let r = ui.button(text);
                w::focus_ring(ui, &r);
                if !r.clicked() {
                    continue;
                }
                match i {
                    0 => self.pick_folder(),
                    1 => {
                        if let Some(f) = rfd::FileDialog::new().set_title("Jeu à ajouter").add_filter("Jeux", &Platform::ALL.iter().flat_map(|p| p.extensions()).collect::<Vec<_>>()).pick_file() {
                            self.add_file(f);
                        }
                    }
                    _ => {
                        self.announce_scan = true;
                        self.rescan();
                    }
                }
            }
        });
        ui.add_space(8.0);
        for p in Platform::ALL {
            let n = self.games.iter().filter(|g| g.platform == p).count();
            w::row(ui, p.name(), |ui| ui.label(if n > 1 { format!("{n} jeux") } else { format!("{n} jeu") }));
        }
        ui.add_space(8.0);
        for note in &self.scan_notes {
            ui.label(RichText::new(note).small().color(MUTED));
        }
        let mut remove = None;
        for (i, f) in self.settings.folders.iter().chain(&self.settings.files).enumerate() {
            ui.horizontal(|ui| {
                let r = ui.button("Retirer");
                w::focus_ring(ui, &r);
                if r.clicked() {
                    remove = Some(i);
                }
                ui.label(RichText::new(f.display().to_string()).font(w::mono(13.0)));
                if !f.exists() {
                    ui.label(RichText::new("introuvable").small().color(MUTED));
                }
            });
        }
        if let Some(i) = remove {
            let n = self.settings.folders.len();
            if i < n {
                self.settings.folders.remove(i);
            } else {
                self.settings.files.remove(i - n);
            }
            self.folders_changed();
        }
    }

    /// Image et options d'une console ; les mêmes dans les paramètres et dans le menu en jeu.
    fn console_settings(&mut self, ui: &mut Ui, p: Platform) -> bool {
        if p == Platform::WiiU {
            self.wii_u_keys(ui);
        }
        let c = self.settings.console_mut(p);
        let mut changed = w::choice(ui, "Filtre", &mut c.filter, &Filter::ALL.map(|f| (f, f.label().to_string())));
        changed |= w::choice(ui, "Taille de l'image", &mut c.scale, &Scale::ALL.map(|s| (s, s.label().to_string())));
        if p != Platform::WiiU {
            changed |= w::steps(ui, "Vitesse du jeu", &mut c.speed, 50..=200, 5, " %");
            ui.label(RichText::new("100 % = vitesse normale. Le son suit, sans devenir aigu. Au-dessus, il faut un PC assez rapide.").small().color(MUTED));
        }
        if p.dual_screen() {
            let sizes = [1, 2, 3, 4, 6, 8].map(|n| (n, if n == 1 { "Origine".to_string() } else { format!("{n}×") }));
            changed |= w::choice(ui, "Définition de la 3D", &mut c.resolution, &sizes);
            ui.label(RichText::new("Selon le moteur, ce réglage peut n'agir qu'au prochain lancement du jeu.").small().color(MUTED));
            changed |= w::choice(ui, "Écrans", &mut c.layout, &NdsLayout::ALL.map(|l| (l, l.label().to_string())));
            changed |= w::toggle(ui, "Inverser les écrans", &mut c.swap_screens);
            if p == Platform::N3ds {
                changed |= self.n3ds_settings(ui);
            }
        } else if p == Platform::WiiU {
            changed |= w::choice(ui, "Définition de la 3D", &mut c.resolution, &[(1, "Origine".to_string()), (2, "2×".into()), (3, "3×".into())]);
            ui.label(RichText::new("Prise en compte au prochain lancement du jeu. 2× et 3× demandent une bonne carte graphique.").small().color(MUTED));
            changed |= w::choice(ui, "Écran", &mut c.wiiu_screen, &WiiUScreen::ALL.map(|s| (s, s.label().to_string())));
            changed |= w::toggle(ui, "GamePad de l'autre côté", &mut c.swap_screens);
            ui.label(RichText::new("La souris touche l'écran du GamePad. En jeu, F6 ou Select + clic du stick droit passe de la télé au GamePad. Avec le téléphone comme manette, il montre l'écran du GamePad et le PC celui de la télé.").small().color(MUTED));
        } else if p == Platform::N64 {
            let sizes = crate::session::N64_SIZES.map(|n| (n, if n == 1 { "Origine".to_string() } else { format!("{n}×") }));
            changed |= w::choice(ui, "Définition de la 3D", &mut c.resolution, &sizes);
            ui.label(RichText::new("Prise en compte au prochain lancement du jeu.").small().color(MUTED));
        } else if p != Platform::Rpgm {
            changed |= w::toggle(ui, "Couleurs d'origine", &mut c.color_correction);
            changed |= w::toggle(ui, "Anti-scintillement", &mut c.frame_blending);
        }
        changed
    }

    /// Les images disque (.wud, .wux, .iso) sont chiffrées : leurs clés viennent de la console du joueur.
    fn wii_u_keys(&mut self, ui: &mut Ui) {
        let keys = self.root.join("system/wiiu/Cemu/keys.txt");
        w::row(ui, "Clés des disques", |ui| {
            let r = ui.button("Importer keys.txt…");
            w::focus_ring(ui, &r);
            if r.clicked() {
                if let Some(f) = rfd::FileDialog::new().set_title("Fichier keys.txt").add_filter("Clés", &["txt"]).pick_file() {
                    let done = std::fs::read(&f).and_then(|d| crate::saves::write_atomic(&keys, &d));
                    let text = done.map_or_else(|e| format!("Import impossible : {e}"), |_| "Clés importées".into());
                    self.toasts.push((text, Instant::now()));
                }
            }
        });
        ui.label(RichText::new("Pour les jeux .wud, .wux et .iso seulement. ReBoy n'en fournit pas : elles se lisent sur ta propre Wii U.").small().color(MUTED));
        ui.add_space(8.0);
    }

    fn n3ds_settings(&mut self, ui: &mut Ui) -> bool {
        let profile = n3ds::short_name(&self.settings.profile);
        let s = &mut self.settings.n3ds;
        let filters = TextureFilter::ALL.map(|f| (f, if f == TextureFilter::None { "Aucun".into() } else { f.core_value().to_string() }));
        let mut changed = w::choice(ui, "Filtre des textures", &mut s.texture_filter, &filters);
        changed |= w::toggle(ui, "Relief rouge et cyan (lunettes)", &mut s.anaglyph);
        if s.anaglyph {
            changed |= w::slider(ui, "Profondeur du relief", &mut s.depth, 0..=100, " %");
        }
        changed |= w::toggle(ui, "Calcul précis des ombres et couleurs (plus lent)", &mut s.accurate_mul);
        changed |= w::toggle(ui, "Textures personnalisées", &mut s.custom_textures);
        ui.add_space(8.0);
        for (label, value, list) in [("Langue de la console", &mut s.language, &N3DS_LANGUAGES), ("Région", &mut s.region, &N3DS_REGIONS)] {
            let mut i = list.iter().position(|(v, _)| v == value).unwrap_or(0);
            let names: Vec<_> = list.iter().enumerate().map(|(i, (_, name))| (i, name.to_string())).collect();
            if w::choice(ui, label, &mut i, &names) {
                *value = list[i].0.into();
                changed = true;
            }
        }
        w::row(ui, "Nom du joueur", |ui| {
            let r = ui.add(egui::TextEdit::singleline(&mut s.username).hint_text(&profile).char_limit(10).desired_width(200.0).margin(vec2(10.0, 8.0)));
            changed |= r.changed();
        });
        ui.label(RichText::new("Quand un jeu ouvre le clavier de la 3DS, le moteur ne sait pas l'afficher et répond ce nom tout seul. Écris donc ici ce que le jeu demande, puis relance-le. Les jeux qui dessinent leur propre clavier marchent normalement, au stylet.").small().color(MUTED));
        changed |= w::toggle(ui, "New 3DS (plus puissante)", &mut s.new_3ds);
        changed |= w::slider(ui, "Vitesse du processeur", &mut s.cpu_clock, 25..=400, " %");
        ui.label(RichText::new("La langue, la région, le nom et le modèle de console sont pris en compte au prochain lancement du jeu.").small().color(MUTED));
        changed
    }

    // ---------- Jeu ----------

    fn game_view(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let area = ui.max_rect();
        let Some(platform) = lock(&self.stage).session.as_ref().map(|s| s.game.platform) else {
            self.view = View::Home;
            return;
        };
        let console = self.settings.console(platform).clone();
        let full = self.sync.pad().full();
        // Seulement l'écran du bas sur le téléphone : celui du haut prend toute la fenêtre
        let on_phone = (platform.dual_screen() || platform == Platform::WiiU) && self.settings.phone_screen && !full && self.sync.pad().connected().is_some();
        let mut split = false;
        if platform == Platform::WiiU {
            let screen = match (on_phone, self.other_screen) {
                (true, _) => Some(WiiUScreen::Vertical),
                (_, true) if console.wiiu_screen == WiiUScreen::Tv => Some(WiiUScreen::GamePad),
                (_, true) => Some(WiiUScreen::Tv),
                _ => None,
            };
            if let Some(s) = &mut lock(&self.stage).session {
                s.show_screen(screen, &self.settings);
                split = s.split();
            }
        }
        let parts = if split { video::tv_only(area, console.scale) } else if on_phone { video::top_only(platform, area, console.scale) } else {
            let f = libretro::frame();
            let size = if platform.own_size() && f.width > 0 && f.height > 0 { (f.width, f.height) } else { platform.frame_size() };
            drop(f);
            video::layout(platform, size, area, &console)
        };
        self.game_input(&ctx, platform, &parts, split);
        if self.view != View::Game {
            return;
        }
        self.draw_stage(ui, area, parts, console, on_phone || full);
        if self.turbo_on(&ctx, platform) && self.menu.is_none() {
            ui.painter().text(area.right_top() + vec2(-14.0, 12.0), Align2::RIGHT_TOP, format!("{}×", self.settings.fast_forward), w::mono(18.0), WHITE);
        }
        if self.settings.show_fps {
            let frames = lock(&self.stage).session.as_ref().map_or(0, |s| s.frames);
            let dt = self.fps.0.elapsed().as_secs_f64();
            if dt >= 1.0 {
                self.fps = (Instant::now(), frames, (frames.saturating_sub(self.fps.1) as f64 / dt).round() as u64);
            }
            ui.painter().text(area.left_top() + vec2(14.0, 12.0), Align2::LEFT_TOP, format!("{} img/s", self.fps.2), w::mono(16.0), WHITE);
        }
        if let Some(page) = self.menu {
            self.game_menu(&ctx, page, platform);
        }
        ctx.request_repaint();
    }

    /// Texte tapé sur le téléphone : une lettre à la fois, tenue assez longtemps pour que le jeu la voie, puis lâchée.
    /// Dit aussi si c'est Entrée, que beaucoup de jeux lisent comme un bouton.
    fn typed_keys(&mut self, ctx: &egui::Context) -> Option<(bool, Vec<u32>)> {
        const HOLD: Duration = Duration::from_millis(60);
        self.typed.extend(self.phone.text.drain(..));
        let c = *self.typed.front()?;
        ctx.request_repaint();
        let since = self.typed_at.get_or_insert_with(Instant::now).elapsed();
        if since < HOLD {
            return Some((c == '\n', input::typed_keys(c)));
        }
        if since >= HOLD * 2 {
            self.typed.pop_front();
            self.typed_at = None;
        }
        Some((false, vec![]))
    }

    fn turbo_on(&self, ctx: &egui::Context, platform: Platform) -> bool {
        // Sur 3DS et Wii U, cette gâchette est le bouton ZR
        let trigger = !matches!(platform, Platform::N3ds | Platform::WiiU) && self.input.is_down("RightTrigger2");
        self.turbo || ctx.input(|i| i.key_down(Key::Tab)) || trigger
    }

    fn game_input(&mut self, ctx: &egui::Context, platform: Platform, parts: &[Part], split: bool) {
        let key = |k| ctx.input(|i| i.key_pressed(k));
        let back = self.menu.is_some() && self.input.was_pressed("East");
        let commands = self.phone.commands.clone();
        let asked = |c| commands.contains(&c);
        if asked(pad::Command::Turbo) {
            self.turbo = !self.turbo;
        }
        if key(Key::Escape) || self.input.menu_pressed() || asked(pad::Command::Menu) || back {
            match self.menu {
                None => self.open_menu(ctx),
                Some(MenuPage::Settings | MenuPage::Controls) => self.menu = Some(MenuPage::Main),
                Some(MenuPage::Main) => self.menu = None,
            }
        }
        if (key(Key::F5) || key(Key::F8)) && !platform.quick_saves() {
            self.toasts.push((NO_QUICK_SAVES.into(), Instant::now()));
        } else if key(Key::F5) {
            self.command(Command::SaveState(self.slot));
        } else if key(Key::F8) {
            self.command(Command::LoadState(self.slot));
        }
        if key(Key::F12) {
            self.screenshot();
        }
        let playing = self.menu.is_none();
        let mut sticks = [0; 4];
        let typing = self.typing || libretro::text_mode();
        if platform == Platform::WiiU {
            let combo = self.input.is_down("Select") && self.input.was_pressed("RightThumb");
            if key(Key::F6) || combo || asked(pad::Command::Screen) {
                self.other_screen = !self.other_screen;
            }
            let mut text = std::mem::take(&mut self.phone.text);
            if playing && typing {
                text += &typed(ctx);
                self.typing &= !text.contains('\n');
            }
            libretro::type_text(&text);
        }
        let (buttons, keys) = match platform {
            _ if !playing => (0, vec![]),
            Platform::Rpgm => {
                let (buttons, keys) = self.input.rpg_maker(ctx, &self.settings.controls, typing);
                match self.typed_keys(ctx) {
                    Some((enter, typed)) => (if enter { buttons | Button::A.bit() } else { buttons }, typed),
                    None => (buttons, keys),
                }
            }
            Platform::N3ds => {
                let (buttons, s) = self.input.n3ds(ctx, &self.settings.controls, self.phone.sticks);
                sticks = s;
                (buttons, vec![])
            }
            Platform::N64 => {
                let (buttons, s) = self.input.n64(ctx, &self.settings.controls_n64, self.phone.sticks);
                sticks = s;
                (buttons, vec![])
            }
            Platform::WiiU => {
                let (buttons, s) = self.input.wii_u(ctx, &self.settings.controls_wiiu, self.phone.sticks, typing);
                sticks = s;
                (buttons, vec![])
            }
            _ => (self.input.mask(ctx, &self.settings.controls, Some(platform)), vec![]),
        };
        libretro::set_sticks(sticks);
        let pressed = bench::on() && lock(&self.stage).session.as_ref().is_some_and(|s| bench::press(s.frames));
        libretro::set_buttons(if pressed { buttons | Button::A.bit() } else { buttons });
        libretro::set_keys(keys);
        let touch = ctx.input(|i| i.pointer.primary_down().then(|| i.pointer.interact_pos()).flatten()).filter(|_| playing);
        // Écran du bas touché sur le téléphone, sinon à la souris
        let phone = self.phone.touch.filter(|_| playing).and_then(|(x, y)| match platform {
            p if p.dual_screen() => {
                let [left, top, w, h] = p.bottom_screen();
                Some((left + x * w, top + y * h))
            }
            Platform::WiiU if split => Some((x, video::TV_PART + y * (1.0 - video::TV_PART))),
            Platform::Rpgm | Platform::WiiU => Some((x, y)),
            _ => None,
        });
        libretro::set_touch(phone.or_else(|| touch.and_then(|pos| {
            // L'écran incrusté passe devant : on cherche en partant du dernier dessiné.
            let p = parts.iter().rev().find(|p| p.dst.contains(pos))?;
            if !p.touch {
                return None;
            }
            let t = (pos - p.dst.min) / p.dst.size();
            Some((p.src.min.x + t.x * p.src.width(), p.src.min.y + t.y * p.src.height()))
        })));
        let turbo = self.turbo_on(ctx, platform);
        let mut stage = lock(&self.stage);
        let (mut fatal, mut frames) = (false, 0);
        if let Some(s) = &mut stage.session {
            s.paused = !playing;
            s.fast_forward = if turbo { self.settings.fast_forward } else { 1 };
            (fatal, frames) = (s.fatal, s.frames);
            if fatal && !s.notices.is_empty() {
                self.error = Some(std::mem::take(&mut s.notices).join(" "));
            }
            if let Some(shot) = &mut self.shot {
                if bench::on() && s.frames / bench::PART > shot.part {
                    shot.part = s.frames / bench::PART;
                    s.commands.push(Command::Screenshot(shot.out.with_extension(format!("{}.png", shot.part))));
                }
                if s.frames >= shot.frames && !shot.asked {
                    s.commands.push(Command::Screenshot(shot.out.clone()));
                    shot.asked = true;
                }
            }
        }
        drop(stage);
        if let Some(why) = libretro::crashed().filter(|_| !fatal && self.view == View::Game) {
            self.failed.store(true, Ordering::Relaxed);
            self.error = Some(format!("Ce jeu s'est arrêté sur une erreur de son programme : {why}"));
            self.quit_game();
        } else if libretro::ended() && !fatal && platform == Platform::WiiU && frames < 5 {
            // Cemu ne dit pas pourquoi : seul son journal le sait
            self.failed.store(true, Ordering::Relaxed);
            let log = self.root.join("system/wiiu/Cemu/log.txt");
            let disc = lock(&self.stage).session.as_ref().is_some_and(|s| s.game.is_wii_u_image());
            let why = if disc {
                "Les images .wud, .wux et .iso sont chiffrées : importe ton fichier keys.txt dans Paramètres > Wii U, ou mets la clé à côté du jeu, sous le même nom avec l'extension .key. Si c'est déjà fait, le fichier est peut-être abîmé."
            } else {
                "Le fichier est peut-être abîmé ou incomplet."
            };
            self.error = Some(format!("Cemu n'a pas pu lancer ce jeu. {why}\n\nDétails : {}", log.display()));
            self.quit_game();
        } else if libretro::ended() && !fatal {
            // « Quitter » choisi dans le jeu
            self.quit_game();
        } else if fatal {
            self.failed.store(true, Ordering::Relaxed);
            self.quit_game();
        }
    }

    fn screenshot(&mut self) {
        let Some(base) = lock(&self.stage).session.as_ref().map(|s| s.paths.base.clone()) else { return };
        let dir = self.root.join("screenshots");
        let path = (1..).map(|i| dir.join(format!("{base} {i:03}.png"))).find(|p| !p.exists()).expect("nom libre");
        self.command(Command::Screenshot(path));
    }

    fn draw_stage(&self, ui: &Ui, rect: Rect, parts: Vec<Part>, console: crate::settings::ConsoleSettings, on_phone: bool) {
        let stage = self.stage.clone();
        let phone = on_phone.then(|| self.sync.clone());
        let draw = move |info: egui::PaintCallbackInfo, painter: &egui_glow::Painter| {
            let k = info.pixels_per_point;
            let parts: Vec<Part> = parts.iter().map(|p| Part { dst: Rect::from_min_max((p.dst.min.to_vec2() * k).to_pos2(), (p.dst.max.to_vec2() * k).to_pos2()), ..*p }).collect();
            let mut stage = lock(&stage);
            let Stage { session, renderer, .. } = &mut *stage;
            if let Some(s) = session {
                s.frame(painter.gl(), renderer, &parts, &console, info.screen_size_px, phone.as_ref().map(|s| s.pad()));
            }
        };
        ui.painter().add(egui::PaintCallback { rect, callback: Arc::new(egui_glow::CallbackFn::new(draw)) });
    }

    fn game_menu(&mut self, ctx: &egui::Context, page: MenuPage, platform: Platform) {
        let Some((title, paths, engine)) = lock(&self.stage).session.as_ref().map(|s| (s.game.title.clone(), s.paths.clone(), s.engine.clone())) else { return };
        let screen = ctx.content_rect();
        ctx.layer_painter(egui::LayerId::new(egui::Order::Middle, egui::Id::unique("voile"))).rect_filled(screen, 0.0, Color32::from_black_alpha(170));
        let frame = egui::Frame::new().fill(SURFACE).stroke(Stroke::new(1.0, LINE)).corner_radius(14.0).inner_margin(24.0);
        egui::Area::new(egui::Id::unique("menu")).order(egui::Order::Foreground).anchor(Align2::CENTER_CENTER, vec2(0.0, 0.0)).show(ctx, |ui| {
            frame.show(ui, |ui| {
                let width = (screen.width() - 90.0).clamp(300.0, 780.0);
                ui.set_width(width);
                egui::ScrollArea::vertical().auto_shrink([false, true]).max_height(screen.height() - 90.0).min_scrolled_height(screen.height() - 90.0).show(ui, |ui| {
                    ui.label(RichText::new(library::without_number(&title)).size(22.0).color(WHITE));
                    ui.label(RichText::new(format!("{} · {engine}", platform.name())).small().color(MUTED));
                    ui.add_space(8.0);
                    match page {
                        MenuPage::Main => self.menu_main(ui, &paths, platform, width),
                        MenuPage::Controls => {
                            self.controls_tab(ui, Some(platform));
                            ui.add_space(8.0);
                            if w::primary(ui, "Retour").clicked() {
                                self.menu = Some(MenuPage::Main);
                            }
                        }
                        MenuPage::Settings => {
                            let mut changed = self.console_settings(ui, platform);
                            changed |= w::slider(ui, "Volume", &mut self.settings.volume, 0..=100, " %");
                            changed |= w::slider(ui, "Avance rapide", &mut self.settings.fast_forward, 2..=8, "×");
                            if changed {
                                self.changed();
                            }
                            ui.add_space(8.0);
                            if w::primary(ui, "Retour").clicked() {
                                self.menu = Some(MenuPage::Main);
                            }
                        }
                    }
                });
            });
        });
    }

    fn menu_main(&mut self, ui: &mut Ui, paths: &SavePaths, platform: Platform, width: f32) {
        let ctx = ui.ctx().clone();
        ui.horizontal_wrapped(|ui| {
            let r = w::primary(ui, "Reprendre");
            if self.focus_first {
                r.request_focus();
                self.focus_first = false;
            }
            if r.clicked() {
                self.menu = None;
            }
            let mut button = |text: &str| {
                let r = ui.button(text);
                w::focus_ring(ui, &r);
                r.clicked()
            };
            if button("Réglages") {
                self.menu = Some(MenuPage::Settings);
            }
            if button("Touches") {
                self.menu = Some(MenuPage::Controls);
            }
            if platform == Platform::WiiU && button("Télé / GamePad") {
                self.other_screen = !self.other_screen;
                self.menu = None;
            }
            if button(if self.turbo { "Vitesse normale" } else { "Avance rapide" }) {
                self.turbo = !self.turbo;
                self.menu = None;
            }
            if platform.in_place() && button(if self.typing { "Clavier : jouer" } else { "Clavier : écrire du texte" }) {
                self.typing = !self.typing;
                self.menu = None;
            }
            if button("Capture") {
                self.screenshot();
            }
            if button("Redémarrer") {
                self.command(Command::Reset);
                self.menu = None;
            }
            if button("Quitter le jeu") {
                self.quit_game();
            }
        });
        ui.add_space(10.0);
        if !platform.quick_saves() {
            ui.label(RichText::new(NO_QUICK_SAVES).color(MUTED));
            ctx.request_repaint();
            return;
        }
        ui.label(RichText::new("Sauvegardes rapides").color(MUTED));
        let cell = (width - 4.0 * 10.0) / 5.0;
        for line in 0..2 {
            ui.horizontal(|ui| {
                for i in line * 5..line * 5 + 5 {
                    let (rect, r) = ui.allocate_exact_size(vec2(cell, cell * 0.72), Sense::click());
                    let used = paths.state(i).exists();
                    let on = self.slot == i;
                    ui.painter().rect_filled(rect, 8.0, SURFACE_HIGH);
                    if let Some(Some(t)) = self.thumbs.get(i).filter(|_| used) {
                        w::cover_art(ui, rect, "", "", Some(t));
                    }
                    let stroke = if on || r.has_focus() || r.hovered() { Stroke::new(if on { 3.0 } else { 1.5 }, WHITE) } else { Stroke::new(1.0, LINE) };
                    ui.painter().rect_stroke(rect, 8.0, stroke, egui::StrokeKind::Inside);
                    let tag = Rect::from_min_size(rect.min + vec2(6.0, 6.0), vec2(24.0, 20.0));
                    ui.painter().rect_filled(tag, 4.0, Color32::from_black_alpha(200));
                    ui.painter().text(tag.center(), Align2::CENTER_CENTER, (i + 1).to_string(), w::mono(13.0), WHITE);
                    if !used {
                        ui.painter().text(rect.center(), Align2::CENTER_CENTER, "Vide", FontId::proportional(13.0), MUTED);
                    }
                    if r.clicked() {
                        self.slot = i;
                    }
                }
            });
        }
        ui.horizontal(|ui| {
            let r = ui.button(format!("Sauvegarder dans {}", self.slot + 1));
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.command(Command::SaveState(self.slot));
                // Le menu se ferme : l'aperçu est relu à la prochaine ouverture
                self.menu = None;
            }
            let used = paths.state(self.slot).exists();
            let r = ui.add_enabled(used, egui::Button::new(format!("Charger {}", self.slot + 1)));
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.command(Command::LoadState(self.slot));
                self.menu = None;
            }
        });
        ctx.request_repaint();
    }

    // ---------- Messages ----------

    fn overlays(&mut self, ctx: &egui::Context) {
        let new: Vec<String> = {
            let mut stage = lock(&self.stage);
            let mut v = std::mem::take(&mut stage.notices);
            if let Some(s) = &mut stage.session {
                v.append(&mut s.notices);
            }
            v
        };
        // Le texte tapé sur Wii U se met à jour sur place
        if new.iter().any(|t| t.starts_with(libretro::TYPING)) {
            self.toasts.retain(|(t, _)| !t.starts_with(libretro::TYPING));
        }
        self.toasts.extend(new.into_iter().map(|t| (t, Instant::now())));
        self.toasts.retain(|(_, t)| t.elapsed() < Duration::from_secs(4));
        if !self.toasts.is_empty() {
            egui::Area::new(egui::Id::unique("messages")).order(egui::Order::Tooltip).anchor(Align2::CENTER_BOTTOM, vec2(0.0, -48.0)).interactable(false).show(ctx, |ui| {
                for (t, _) in &self.toasts {
                    egui::Frame::new().fill(WHITE).corner_radius(8.0).inner_margin(egui::Margin::symmetric(16, 10)).show(ui, |ui| {
                        ui.label(RichText::new(t).color(BLACK));
                    });
                }
            });
            ctx.request_repaint_after(Duration::from_millis(200));
        }
        if let Some(g) = self.pending.as_ref().filter(|g| g.platform.in_place()) {
            egui::Modal::new(egui::Id::unique("chargement")).show(ctx, |ui| {
                let wii_u = g.platform == Platform::WiiU;
                let width = if wii_u { (ctx.content_rect().width() - 90.0).clamp(300.0, 780.0) } else { 460.0 };
                ui.set_max_width(width);
                ui.label(RichText::new(format!("Chargement de {}…", g.label())).size(20.0).color(WHITE));
                ui.label(if g.platform == Platform::WiiU {
                    "Un jeu Wii U peut demander une minute, surtout la première fois. La fenêtre ne répond pas pendant ce temps."
                } else {
                    "Un gros jeu RPG Maker peut demander une trentaine de secondes. La fenêtre ne répond pas pendant ce temps."
                });
                if wii_u {
                    ui.add_space(8.0);
                    keys::game_pad(ui, &self.settings.controls_wiiu, width, None);
                }
            });
        }
        if let Some(e) = &self.error {
            let mut close = false;
            let r = egui::Modal::new(egui::Id::unique("erreur")).show(ctx, |ui| {
                ui.set_max_width(460.0);
                ui.label(RichText::new("Impossible de lancer le jeu").size(20.0).color(WHITE));
                ui.label(e);
                let b = w::primary(ui, "OK");
                b.request_focus();
                close = b.clicked();
            });
            if close || r.should_close() {
                self.error = None;
            }
        }
    }

    /// Ferme la partie dans une fonction de dessin, où le contexte OpenGL est garanti actif.
    fn finish_closing(&self, ui: &Ui) {
        if !lock(&self.stage).closing {
            return;
        }
        let stage = self.stage.clone();
        let close = move |_: egui::PaintCallbackInfo, painter: &egui_glow::Painter| {
            let mut stage = lock(&stage);
            if let Some(s) = stage.session.take() {
                let notices = s.close(painter.gl(), &mut stage.renderer);
                stage.notices.extend(notices);
            }
            stage.closing = false;
        };
        ui.painter().add(egui::PaintCallback { rect: ui.max_rect(), callback: Arc::new(egui_glow::CallbackFn::new(close)) });
        ui.ctx().request_repaint();
    }
}

/// Diffusion du téléphone vers ce PC.
impl App {
    fn cast_events(&mut self) {
        let Some(info) = self.cast.info() else {
            self.cast_told = false;
            if self.view == View::Cast {
                self.cast_audio = None;
                self.go(View::Home);
                self.home.reset();
            }
            return;
        };
        if self.view == View::Cast {
            return;
        }
        if self.view == View::Game || lock(&self.stage).session.is_some() {
            // La partie en cours passe avant
            if !std::mem::replace(&mut self.cast_told, true) {
                self.toasts.push(("Ton téléphone veut s'afficher ici : quitte d'abord cette partie".into(), Instant::now()));
            }
            return;
        }
        self.home.overlay = None;
        self.home.intro = None;
        self.waiting = None;
        self.cast_audio = Some(Audio::open());
        self.view = View::Cast;
        let what = if info.title.is_empty() { "Téléphone".into() } else { info.title };
        self.toasts.push((format!("{what} : diffusé depuis le téléphone. Échap pour arrêter."), Instant::now()));
    }

    fn cast_view(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let area = ui.max_rect();
        ui.painter().rect_filled(area, 0.0, BLACK);
        if ctx.input(|i| i.key_pressed(Key::Escape)) {
            self.cast.stop();
            return;
        }
        let Some(info) = self.cast.info() else { return };
        self.cast.set_buttons(match info.platform {
            _ if !ctx.input(|i| i.focused) => 0,
            Some(Platform::N64) => self.input.n64_cast(&ctx, &self.settings.controls_n64),
            p => self.input.mask(&ctx, &self.settings.controls, p),
        });
        if let (Some(audio), Some((data, rate))) = (&mut self.cast_audio, self.cast.sound()) {
            audio.volume = self.settings.gain();
            audio.push(&data, rate);
        }
        let mut frame = self.cast_frame.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(p) = self.cast.picture() {
            *frame = libretro::Frame { width: p.width, height: p.height, pixels: p.pixels, hardware: false, fresh: true };
        }
        let size = (frame.width, frame.height);
        drop(frame);
        if size.0 > 0 {
            // Un jeu prend les réglages d'image de sa console ; l'interface du téléphone est seulement lissée
            let console = info.platform.map(|p| self.settings.console(p).clone());
            let (scale, filter) = console.map_or((Scale::Fit, Filter::Smooth), |c| (c.scale, c.filter));
            let parts = video::whole(size, area, scale);
            let (stage, frame) = (self.stage.clone(), self.cast_frame.clone());
            let draw = move |i: egui::PaintCallbackInfo, painter: &egui_glow::Painter| {
                let k = i.pixels_per_point;
                let parts: Vec<Part> = parts.iter().map(|p| Part { dst: Rect::from_min_max((p.dst.min.to_vec2() * k).to_pos2(), (p.dst.max.to_vec2() * k).to_pos2()), ..*p }).collect();
                let mut frame = frame.lock().unwrap_or_else(|e| e.into_inner());
                let renderer = &mut lock(&stage).renderer;
                renderer.upload(painter.gl(), &mut frame);
                renderer.draw(painter.gl(), &frame, &parts, filter, i.screen_size_px);
            };
            ui.painter().add(egui::PaintCallback { rect: area, callback: Arc::new(egui_glow::CallbackFn::new(draw)) });
        }
        if self.settings.show_fps {
            ui.painter().text(area.left_top() + vec2(14.0, 12.0), Align2::LEFT_TOP, format!("{} × {} · {} ms", size.0, size.1, self.cast.delay()), w::mono(16.0), WHITE);
        }
        ctx.request_repaint();
    }
}

/// Jeu entièrement sur le téléphone : il voit aussi les menus de ReBoy, et y touche comme à la souris.
impl App {
    fn phone_pointer(&mut self, raw: &mut egui::RawInput) {
        let touch = if self.sync.pad().full() { self.phone.touch } else { None };
        let size = raw.screen_rect.unwrap_or_else(|| self.ctx.content_rect()).size();
        let button = |pos, pressed| egui::Event::PointerButton { pos, button: egui::PointerButton::Primary, pressed, modifiers: Default::default() };
        let now = touch.map(|(x, y)| egui::pos2(x * size.x, y * size.y));
        match (self.phone_finger, now) {
            (None, Some(p)) => raw.events.extend([egui::Event::PointerMoved(p), button(p, true)]),
            (Some(old), Some(p)) if old != p => raw.events.push(egui::Event::PointerMoved(p)),
            (Some(old), None) => raw.events.extend([button(old, false), egui::Event::PointerGone]),
            _ => {}
        }
        self.phone_finger = now;
    }

    fn serve_phone(&mut self, ctx: &egui::Context) {
        let playing = self.view == View::Cast || self.view == View::Game && self.menu.is_none();
        let connected = self.sync.pad().connected().is_some();
        // Ni le téléphone ni une manette ne comptent comme une activité pour Windows, qui éteindrait l'écran
        if (connected || playing) && self.kept_awake.is_none_or(|t| t.elapsed() > Duration::from_secs(20)) {
            self.kept_awake = Some(Instant::now());
            #[cfg(windows)]
            unsafe {
                use windows::Win32::System::Power::{SetThreadExecutionState, ES_DISPLAY_REQUIRED, ES_SYSTEM_REQUIRED};
                SetThreadExecutionState(ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED);
            }
        }
        if !self.sync.pad().full() {
            return;
        }
        // Une fenêtre réduite ne dessine plus rien
        if ctx.input(|i| i.viewport().minimized) == Some(true) {
            ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(false));
        }
        if playing || self.window_sent.elapsed() < Duration::from_millis(30) {
            return;
        }
        self.window_sent = Instant::now();
        let (stage, sync) = (self.stage.clone(), self.sync.clone());
        let draw = move |info: egui::PaintCallbackInfo, painter: &egui_glow::Painter| {
            if let Some((width, height, pixels)) = lock(&stage).renderer.read_window(painter.gl(), info.screen_size_px) {
                sync.pad().show(pad::Shot { view: pad::View::Window, width, height, pixels });
            }
        };
        let rect = ctx.content_rect();
        // Tout au-dessus : dessiné en dernier
        ctx.layer_painter(egui::LayerId::new(egui::Order::Debug, egui::Id::unique("téléphone")))
            .add(egui::PaintCallback { rect, callback: Arc::new(egui_glow::CallbackFn::new(draw)) });
    }
}

impl eframe::App for App {
    fn raw_input_hook(&mut self, _ctx: &egui::Context, raw: &mut egui::RawInput) {
        self.input.poll();
        self.phone = self.sync.pad().take();
        self.input.set_phone(self.phone.mask, self.phone.pressed);
        if self.view != View::Cast && (self.view != View::Game || self.menu.is_some()) {
            if self.waiting.is_none() {
                raw.events.extend(self.input.navigation());
            }
            self.phone_pointer(raw);
            // Tapé sur le téléphone : comme au clavier du PC
            raw.events.extend(input::typed_events(&std::mem::take(&mut self.phone.text)));
        }
    }

    fn ui(&mut self, ui: &mut Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        if ctx.input(|i| i.key_pressed(Key::F11)) {
            self.toggle_fullscreen(&ctx);
        }
        // Retour sur la fenêtre : des jeux ont pu être copiés entre-temps
        if self.view != View::Game && ctx.input(|i| i.events.iter().any(|e| matches!(e, egui::Event::WindowFocused(true)))) {
            self.rescan();
        }
        self.scan_result();
        if let Some(text) = self.importing.as_ref().and_then(|r| r.try_recv().ok()) {
            self.importing = None;
            self.toasts.push((text, Instant::now()));
        }
        if self.announce > 0 {
            self.announce -= 1;
            ctx.request_repaint();
        } else if self.pending.is_some() && lock(&self.stage).session.is_none() {
            if let Some(g) = self.pending.take() {
                self.start(&g);
            }
        }
        self.capture_binding(&ctx);
        let dropped = ctx.input(|i| i.raw.dropped_files.first().map(|f| f.path().to_path_buf()));
        if let (Some(p), true) = (dropped, self.view != View::Game) {
            if p.is_dir() {
                self.settings.add_folder(p);
                self.folders_changed();
            } else {
                if Game::from_path(&p).is_some() {
                    self.add_file(p.clone());
                }
                self.play_path(&p);
            }
        }

        self.cast_events();
        if self.view == View::Cast {
            egui::CentralPanel::no_frame().show(ui, |ui| self.cast_view(ui));
        } else if self.view == View::Game {
            egui::CentralPanel::no_frame().show(ui, |ui| {
                ui.painter().rect_filled(ui.max_rect(), 0.0, BLACK);
                self.game_view(ui);
                self.finish_closing(ui);
            });
        } else {
            let settings = matches!(self.view, View::Settings(_));
            if settings && self.nav(&ctx).back && self.waiting.is_none() && self.error.is_none() {
                self.go(View::Home);
            }
            egui::CentralPanel::no_frame().show(ui, |ui| {
                self.finish_closing(ui);
                match self.view {
                    View::Settings(tab) => {
                        self.paint_background(ui, ui.max_rect());
                        ui.painter().rect_filled(ui.max_rect(), 0.0, Color32::from_black_alpha(205));
                        let inner = ui.max_rect().shrink2(vec2(28.0, 14.0));
                        ui.scope_builder(egui::UiBuilder::new().max_rect(inner), |ui| self.settings_view(ui, tab));
                    }
                    _ => self.reboy_mode(ui),
                }
            });
            // Les manettes n'envoient pas d'événement à la fenêtre : on les relit régulièrement.
            // Le fond s'anime quand la fenêtre est au premier plan.
            let animated = ctx.input(|i| i.focused);
            let pad = !self.input.names().is_empty() || self.sync.pad().connected().is_some();
            ctx.request_repaint_after(Duration::from_millis(if animated || pad { 16 } else { 1000 }));
        }
        self.sync_events();
        self.overlays(&ctx);
        self.serve_phone(&ctx);
        self.sync.pad().set_status(match &lock(&self.stage).session {
            Some(s) if self.view == View::Game => pad::Status { platform: Some(s.game.platform), menu: self.menu.is_some(), turbo: self.turbo, typing: libretro::text_mode(), title: s.game.title.clone() },
            _ => Default::default(),
        });
        // La partie n'est vraiment finie qu'une fois sa dernière sauvegarde écrite
        self.sync.set_running(lock(&self.stage).session.as_ref().map(|s| s.paths.sav()).as_deref());

        if let Some(shot) = &mut self.shot {
            if shot.asked && shot.out.is_file() {
                if let Some((game, out)) = shot.next.pop_front() {
                    (shot.out, shot.asked) = (out, false);
                    self.quit_game();
                    self.play_path(&game);
                } else {
                    ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                }
            } else if self.error.is_some() || (self.view != View::Game && self.pending.is_none()) || self.started.elapsed() > Duration::from_secs(if bench::on() { 900 } else { 120 }) {
                eprintln!("Capture impossible : {}", self.error.as_deref().or(self.toasts.last().map(|t| t.0.as_str())).unwrap_or("délai dépassé"));
                self.failed.store(true, Ordering::Relaxed);
                ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            }
        }
    }

    fn on_exit(&mut self, gl: Option<&glow::Context>) {
        if self.view == View::Game {
            self.quit_game();
        }
        let mut stage = lock(&self.stage);
        if let Some(mut s) = stage.session.take() {
            s.flush(); // d'abord la sauvegarde, quoi qu'il arrive ensuite
            if let Some(gl) = gl {
                s.close(gl, &mut stage.renderer);
            }
        }
        drop(stage);
        self.settings.save(&self.root);
    }
}

const NO_QUICK_SAVES: &str = "Pas de sauvegarde rapide sur Wii U : utilise celle du jeu.";

/// Ce que le joueur vient d'écrire au clavier : « \u{8} » efface, « \n » valide.
fn typed(ctx: &egui::Context) -> String {
    ctx.input(|i| {
        i.events.iter().fold(String::new(), |mut s, e| {
            match e {
                egui::Event::Text(t) => s.push_str(t),
                egui::Event::Key { key: Key::Backspace, pressed: true, .. } => s.push('\u{8}'),
                egui::Event::Key { key: Key::Enter, pressed: true, .. } => s.push('\n'),
                _ => {}
            }
            s
        })
    })
}

fn key_label(k: Key) -> &'static str {
    match k {
        Key::ArrowUp => "Flèche haut",
        Key::ArrowDown => "Flèche bas",
        Key::ArrowLeft => "Flèche gauche",
        Key::ArrowRight => "Flèche droite",
        Key::Enter => "Entrée",
        Key::Backspace => "Retour arrière",
        Key::Space => "Espace",
        k => k.name(),
    }
}

fn open_folder(path: &Path) {
    let program = if cfg!(windows) { "explorer" } else if cfg!(target_os = "macos") { "open" } else { "xdg-open" };
    if let Err(e) = std::process::Command::new(program).arg(path).spawn() {
        eprintln!("{program} : {e}");
    }
}
