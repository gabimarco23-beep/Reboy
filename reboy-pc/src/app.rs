//! Fenêtre de ReBoy : accueil, paramètres, jeu et menu en jeu.

use crate::covers::Covers;
use crate::input::{self, Input};
use crate::library::{self, Game};
use crate::libretro;
use crate::pad;
use crate::platform::{Button, Platform};
use crate::saves::SavePaths;
use crate::session::{self, Command, Session, SLOTS};
use crate::settings::{Filter, NdsLayout, Scale, Settings};
use crate::sync::{Event, SaveSync};
use crate::ui::{self as w, BLACK, LINE, MUTED, SURFACE, SURFACE_HIGH, WHITE};
use crate::video::{self, Part, Renderer};
use eframe::egui::{self, pos2, vec2, Align, Align2, Color32, FontId, Key, Layout, Rect, RichText, Sense, Stroke, Ui};
use eframe::{egui_glow, glow};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

pub enum Start {
    Home,
    Game(PathBuf),
    Shot { game: PathBuf, out: PathBuf, frames: u64 },
}

struct Shot {
    out: PathBuf,
    frames: u64,
    asked: bool,
}

#[derive(Clone, Copy, PartialEq)]
enum Tab {
    General,
    Controls,
    Phone,
    Console(Platform),
}

#[derive(PartialEq)]
enum View {
    Home,
    Settings(Tab),
    Game,
}

#[derive(Clone, Copy, PartialEq)]
enum MenuPage {
    Main,
    Settings,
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
    settings: Settings,
    games: Vec<Game>,
    covers: Covers,
    input: Input,
    view: View,
    stage: Arc<Mutex<Stage>>,
    menu: Option<MenuPage>,
    slot: usize,
    thumbs: Vec<Option<egui::TextureHandle>>,
    turbo: bool,
    waiting: Option<Waiting>,
    toasts: Vec<(String, Instant)>,
    error: Option<String>,
    started: Instant,
    shot: Option<Shot>,
    failed: Arc<AtomicBool>,
    profile_edit: String,
    focus_first: bool,
    sync: SaveSync,
    /// Touches reçues du téléphone pour cette image.
    phone: pad::Pad,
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
        let mut app = App {
            games: library::scan(&settings),
            covers: Covers::new(&root, &cc.egui_ctx),
            input: Input::new(),
            view: View::Home,
            stage: Arc::new(Mutex::new(Stage { session: None, renderer, closing: false, notices: vec![] })),
            menu: None,
            slot: 0,
            thumbs: vec![],
            turbo: false,
            waiting: None,
            toasts: vec![],
            error: None,
            started: Instant::now(),
            shot: None,
            failed,
            profile_edit: settings.profile.clone(),
            focus_first: true,
            sync,
            phone: Default::default(),
            root,
            settings,
        };
        match start {
            Start::Home => {}
            Start::Game(p) => app.play_path(&p),
            Start::Shot { game, out, frames } => {
                app.shot = Some(Shot { out, frames, asked: false });
                app.play_path(&game);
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
        let mut stage = lock(&self.stage);
        if stage.session.is_some() {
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
                self.menu = None;
                self.turbo = false;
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
        self.view = View::Home;
        self.menu = None;
        self.focus_first = true;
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

    // ---------- Accueil ----------

    fn header(&mut self, ui: &mut Ui, title: &str) {
        ui.horizontal(|ui| {
            if w::logo(ui, 44.0).on_hover_text("Accueil").clicked() {
                self.view = View::Home;
            }
            ui.add_space(6.0);
            ui.label(RichText::new(title).size(26.0).color(WHITE));
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if self.view == View::Home {
                    let r = ui.button("Paramètres");
                    w::focus_ring(ui, &r);
                    if r.clicked() {
                        self.view = View::Settings(Tab::General);
                    }
                } else {
                    let r = ui.button("Retour");
                    w::focus_ring(ui, &r);
                    if r.clicked() {
                        self.view = View::Home;
                    }
                }
                ui.label(RichText::new(&self.settings.profile).color(MUTED));
                if let Some(n) = self.sync.pad().connected().or(self.input.names().first().cloned()) {
                    ui.label(RichText::new(format!("Manette : {n}")).small().color(MUTED));
                }
            });
        });
        ui.add_space(14.0);
    }

    fn home(&mut self, ui: &mut Ui) {
        self.header(ui, "ReBoy");
        let mut launch = None;
        let mut add_folder = None;
        egui::ScrollArea::vertical().auto_shrink(false).show(ui, |ui| {
            let last = self
                .games
                .iter()
                .filter_map(|g| Some((self.settings.games.get(&g.key())?.last_played, g)))
                .filter(|(t, _)| *t > 0)
                .max_by_key(|(t, _)| *t)
                .map(|(_, g)| g.clone());
            if let Some(g) = &last {
                if self.resume_card(ui, g) {
                    launch = Some(g.clone());
                }
                ui.add_space(12.0);
            }
            for p in Platform::ALL {
                let games: Vec<Game> = self.games.iter().filter(|g| g.platform == p).cloned().collect();
                ui.horizontal(|ui| {
                    ui.label(RichText::new(p.name()).font(w::mono(24.0)).color(WHITE));
                    ui.label(RichText::new(match games.len() {
                        0 => String::new(),
                        1 => "1 jeu".into(),
                        n => format!("{n} jeux"),
                    }).color(MUTED));
                });
                if games.is_empty() {
                    ui.horizontal(|ui| {
                        let chosen = !self.settings.console(p).folders.is_empty();
                        ui.label(RichText::new(if chosen { "Aucun jeu trouvé dans le dossier choisi." } else { "Choisis le dossier où sont tes jeux." }).color(MUTED));
                        let r = ui.button("Choisir un dossier");
                        w::focus_ring(ui, &r);
                        if r.clicked() {
                            add_folder = Some(p);
                        }
                    });
                } else {
                    ui.horizontal_wrapped(|ui| {
                        ui.spacing_mut().item_spacing = vec2(16.0, 14.0);
                        for g in &games {
                            let cover = self.covers.get(ui.ctx(), g, self.settings.online_covers);
                            let r = w::card(ui, 150.0, &g.title, p.name(), cover.as_ref());
                            if self.focus_first && last.is_none() {
                                r.request_focus();
                                self.focus_first = false;
                            }
                            if r.clicked() {
                                launch = Some(g.clone());
                            }
                        }
                    });
                }
                ui.add_space(16.0);
            }
        });
        if let Some(g) = launch {
            self.play(&g);
        }
        if let Some(p) = add_folder {
            self.add_folder(p);
        }
    }

    fn resume_card(&mut self, ui: &mut Ui, g: &Game) -> bool {
        let width = ui.available_width().min(760.0);
        let (rect, res) = ui.allocate_exact_size(vec2(width, 170.0), Sense::click());
        if self.focus_first {
            res.request_focus();
            self.focus_first = false;
        }
        let lit = res.hovered() || res.has_focus();
        let cover = self.covers.get(ui.ctx(), g, self.settings.online_covers);
        let p = ui.painter();
        p.rect_filled(rect, 14.0, if lit { SURFACE_HIGH } else { SURFACE });
        p.rect_stroke(rect, 14.0, if lit { Stroke::new(2.5, WHITE) } else { Stroke::new(1.0, LINE) }, egui::StrokeKind::Inside);
        let art = Rect::from_min_size(rect.min + vec2(14.0, 14.0), vec2(142.0, 142.0));
        p.rect_filled(art, 8.0, BLACK);
        w::cover_art(ui, art, "", g.platform.name(), cover.as_ref());
        let x = art.right() + 22.0;
        let p = ui.painter();
        p.text(pos2(x, rect.top() + 34.0), Align2::LEFT_CENTER, "REPRENDRE", FontId::proportional(13.0), MUTED);
        let galley = p.layout(g.title.clone(), FontId::proportional(26.0), WHITE, rect.right() - x - 80.0);
        let h = galley.size().y;
        p.with_clip_rect(rect.shrink(10.0)).galley(pos2(x, rect.top() + 50.0), galley, WHITE);
        let minutes = self.settings.games.get(&g.key()).map_or(0, |m| m.play_seconds / 60);
        let info = if minutes >= 60 { format!("{}  ·  {} h {:02}", g.platform.name(), minutes / 60, minutes % 60) } else { format!("{}  ·  {minutes} min", g.platform.name()) };
        p.text(pos2(x, (rect.top() + 62.0 + h).min(rect.bottom() - 18.0)), Align2::LEFT_CENTER, info, FontId::proportional(14.0), MUTED);
        let c = pos2(rect.right() - 42.0, rect.center().y);
        p.add(egui::Shape::convex_polygon(vec![c + vec2(-10.0, -15.0), c + vec2(15.0, 0.0), c + vec2(-10.0, 15.0)], WHITE, Stroke::NONE));
        res.on_hover_cursor(egui::CursorIcon::PointingHand).clicked()
    }

    fn add_folder(&mut self, p: Platform) {
        let picked = rfd::FileDialog::new().set_title(format!("Dossier des jeux {}", p.name())).pick_folder();
        if let Some(dir) = picked {
            let folders = &mut self.settings.console_mut(p).folders;
            if !folders.contains(&dir) {
                folders.push(dir);
            }
            self.settings.save(&self.root);
            self.games = library::scan(&self.settings);
        }
    }

    // ---------- Paramètres ----------

    fn settings_view(&mut self, ui: &mut Ui, tab: Tab) {
        self.header(ui, "Paramètres");
        ui.horizontal_wrapped(|ui| {
            let tabs = [(Tab::General, "Général"), (Tab::Controls, "Touches"), (Tab::Phone, "Téléphone")]
                .into_iter()
                .chain(Platform::ALL.map(|p| (Tab::Console(p), p.name())));
            for (t, name) in tabs {
                let on = t == tab;
                let r = ui.add(egui::Button::new(RichText::new(name).color(if on { BLACK } else { WHITE })).fill(if on { WHITE } else { SURFACE_HIGH }));
                w::focus_ring(ui, &r);
                if r.clicked() {
                    self.view = View::Settings(t);
                    self.waiting = None;
                }
            }
        });
        ui.add_space(10.0);
        egui::ScrollArea::vertical().id_salt("reglages").auto_shrink(false).show(ui, |ui| match tab {
            Tab::General => self.general_tab(ui),
            Tab::Controls => self.controls_tab(ui),
            Tab::Phone => self.phone_tab(ui),
            Tab::Console(p) => {
                self.folders(ui, p);
                ui.add_space(10.0);
                if self.console_settings(ui, p) {
                    self.changed();
                }
            }
        });
    }

    fn general_tab(&mut self, ui: &mut Ui) {
        let mut changed = false;
        w::row(ui, "Profil", |ui| {
            let r = ui.add(egui::TextEdit::singleline(&mut self.profile_edit).desired_width(220.0).margin(vec2(10.0, 8.0)));
            if r.lost_focus() {
                let name = self.profile_edit.trim();
                if name.is_empty() {
                    self.profile_edit = self.settings.profile.clone();
                } else if name != self.settings.profile {
                    self.settings.profile = name.to_string();
                    changed = true;
                }
            }
        });
        ui.label(RichText::new("Mets le même nom de profil que sur ton téléphone : il fait partie du nom des sauvegardes.").small().color(MUTED));
        changed |= w::slider(ui, "Volume", &mut self.settings.volume, 0..=100, " %");
        changed |= w::slider(ui, "Avance rapide", &mut self.settings.fast_forward, 2..=8, "×");
        if w::toggle(ui, "Plein écran (F11)", &mut self.settings.fullscreen) {
            ui.ctx().send_viewport_cmd(egui::ViewportCommand::Fullscreen(self.settings.fullscreen));
            changed = true;
        }
        changed |= w::toggle(ui, "Jaquettes en ligne", &mut self.settings.online_covers);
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
        ui.label("Une fois associé, le téléphone partage ses sauvegardes GBA, GBC et NDS avec ce PC, et peut servir de manette (mode ReboyRemote).");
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
        if w::toggle(ui, "Écran du bas NDS sur le téléphone", &mut self.settings.phone_screen) {
            self.changed();
        }
        let pad = self.sync.pad().connected();
        ui.label(RichText::new(match &pad {
            Some(n) => format!("{n} sert de manette en ce moment."),
            None => "Pour jouer avec le téléphone comme manette, ouvre « Mode ReboyRemote » dans ReBoy sur le téléphone.".into(),
        }).small().color(MUTED));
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

    fn controls_tab(&mut self, ui: &mut Ui) {
        let pads = self.input.names();
        ui.label(RichText::new(if pads.is_empty() { "Aucune manette branchée. Xbox, PS4, PS5 et Switch Pro sont reconnues.".to_string() } else { format!("Manette : {}", pads.join(", ")) }).color(MUTED));
        egui::Grid::new("touches").num_columns(3).spacing(vec2(24.0, 8.0)).show(ui, |ui| {
            for t in ["Bouton", "Clavier", "Manette"] {
                ui.label(RichText::new(t).color(MUTED));
            }
            ui.end_row();
            for b in Button::ALL {
                ui.label(b.label());
                let keys = self.settings.controls.keys.get(&b).map(|k| k.iter().map(|k| key_label(*k)).collect::<Vec<_>>().join(" ou ")).unwrap_or_default();
                let pad = self.settings.controls.pad.get(&b).map(|n| input::pad_label(n).to_string()).unwrap_or_default();
                for (what, text) in [(Waiting::Key(b), keys), (Waiting::Pad(b), pad)] {
                    let waiting = self.waiting.as_ref() == Some(&what);
                    let r = ui.add_sized(vec2(190.0, 34.0), egui::Button::new(if waiting { "Appuie…".to_string() } else { text }));
                    w::focus_ring(ui, &r);
                    if r.clicked() {
                        self.waiting = Some(what);
                    }
                }
                ui.end_row();
            }
        });
        ui.add_space(8.0);
        let r = ui.button("Touches d'origine");
        w::focus_ring(ui, &r);
        if r.clicked() {
            self.settings.controls = Default::default();
            self.changed();
        }
        ui.label(RichText::new("En jeu : Échap ou bouton central = menu, Tab ou RT = avance rapide, F5 = sauvegarde rapide, F8 = la charger, F12 = capture.").small().color(MUTED));
    }

    /// Une touche attendue par l'écran « Touches ».
    fn capture_binding(&mut self, ctx: &egui::Context) {
        let Some(waiting) = &self.waiting else { return };
        let key = ctx.input(|i| i.events.iter().find_map(|e| if let egui::Event::Key { key, pressed: true, .. } = e { Some(*key) } else { None }));
        if key == Some(Key::Escape) {
            self.waiting = None;
            return;
        }
        match waiting {
            Waiting::Key(b) => {
                let Some(k) = key else { return };
                let keys = &mut self.settings.controls.keys;
                keys.values_mut().for_each(|v| v.retain(|x| *x != k)); // une touche ne sert qu'à un bouton
                keys.insert(*b, vec![k]);
            }
            Waiting::Pad(b) => {
                let Some(n) = self.input.pressed.first().cloned() else { return };
                self.settings.controls.pad.retain(|_, x| *x != n);
                self.settings.controls.pad.insert(*b, n);
            }
        }
        self.waiting = None;
        self.changed();
    }

    fn folders(&mut self, ui: &mut Ui, p: Platform) {
        let mut remove = None;
        for (i, f) in self.settings.console(p).folders.iter().enumerate() {
            w::row(ui, if i == 0 { "Dossiers de jeux" } else { "" }, |ui| {
                ui.label(RichText::new(f.display().to_string()).font(w::mono(13.0)));
                let r = ui.button("Retirer");
                w::focus_ring(ui, &r);
                if r.clicked() {
                    remove = Some(i);
                }
            });
        }
        if let Some(i) = remove {
            self.settings.console_mut(p).folders.remove(i);
            self.settings.save(&self.root);
            self.games = library::scan(&self.settings);
        }
        ui.horizontal(|ui| {
            let r = ui.button("Ajouter un dossier");
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.add_folder(p);
            }
            let r = ui.button("Rechercher à nouveau");
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.games = library::scan(&self.settings);
                self.toasts.push((format!("{} jeux trouvés", self.games.iter().filter(|g| g.platform == p).count()), Instant::now()));
            }
        });
    }

    /// Image et options d'une console ; les mêmes dans les paramètres et dans le menu en jeu.
    fn console_settings(&mut self, ui: &mut Ui, p: Platform) -> bool {
        let c = self.settings.console_mut(p);
        let mut changed = w::choice(ui, "Filtre", &mut c.filter, &Filter::ALL.map(|f| (f, f.label().to_string())));
        changed |= w::choice(ui, "Taille de l'image", &mut c.scale, &Scale::ALL.map(|s| (s, s.label().to_string())));
        if p == Platform::Nds {
            let sizes = [1, 2, 3, 4, 6, 8].map(|n| (n, if n == 1 { "Origine".to_string() } else { format!("{n}×") }));
            changed |= w::choice(ui, "Définition de la 3D", &mut c.resolution, &sizes);
            ui.label(RichText::new("Selon le moteur, ce réglage peut n'agir qu'au prochain lancement du jeu.").small().color(MUTED));
            changed |= w::choice(ui, "Écrans", &mut c.layout, &NdsLayout::ALL.map(|l| (l, l.label().to_string())));
            changed |= w::toggle(ui, "Inverser les écrans", &mut c.swap_screens);
        } else {
            changed |= w::toggle(ui, "Couleurs d'origine", &mut c.color_correction);
            changed |= w::toggle(ui, "Anti-scintillement", &mut c.frame_blending);
        }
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
        let on_phone = platform == Platform::Nds && self.settings.phone_screen && self.sync.pad().connected().is_some();
        let parts = if on_phone { video::top_only(area, console.scale) } else { video::layout(platform, area, &console) };
        self.game_input(&ctx, platform, &parts);
        if self.view != View::Game {
            return;
        }
        self.draw_stage(ui, area, parts, console, on_phone);
        if self.turbo_on(&ctx) && self.menu.is_none() {
            ui.painter().text(area.right_top() + vec2(-14.0, 12.0), Align2::RIGHT_TOP, format!("{}×", self.settings.fast_forward), w::mono(18.0), WHITE);
        }
        if let Some(page) = self.menu {
            self.game_menu(&ctx, page, platform);
        }
        ctx.request_repaint();
    }

    fn turbo_on(&self, ctx: &egui::Context) -> bool {
        self.turbo || ctx.input(|i| i.key_down(Key::Tab)) || self.input.is_down("RightTrigger2")
    }

    fn game_input(&mut self, ctx: &egui::Context, platform: Platform, parts: &[Part]) {
        let key = |k| ctx.input(|i| i.key_pressed(k));
        let back = self.menu.is_some() && self.input.was_pressed("East");
        let asked = |c| self.phone.commands.contains(&c);
        if asked(pad::Command::Turbo) {
            self.turbo = !self.turbo;
        }
        if key(Key::Escape) || self.input.menu_pressed() || asked(pad::Command::Menu) || back {
            match self.menu {
                None => self.open_menu(ctx),
                Some(MenuPage::Settings) => self.menu = Some(MenuPage::Main),
                Some(MenuPage::Main) => self.menu = None,
            }
        }
        if key(Key::F5) {
            self.command(Command::SaveState(self.slot));
        }
        if key(Key::F8) {
            self.command(Command::LoadState(self.slot));
        }
        if key(Key::F12) {
            self.screenshot();
        }
        let playing = self.menu.is_none();
        libretro::set_buttons(if playing { self.input.mask(ctx, &self.settings.controls) } else { 0 });
        let touch = ctx.input(|i| i.pointer.primary_down().then(|| i.pointer.interact_pos()).flatten()).filter(|_| playing);
        // Écran du bas touché sur le téléphone, sinon à la souris
        let phone = self.phone.touch.filter(|_| playing && platform == Platform::Nds).map(|(x, y)| (x, 0.5 + y * 0.5));
        libretro::set_touch(phone.or_else(|| touch.and_then(|pos| {
            // L'écran incrusté passe devant : on cherche en partant du dernier dessiné.
            let p = parts.iter().rev().find(|p| p.dst.contains(pos))?;
            if !p.touch {
                return None;
            }
            let t = (pos - p.dst.min) / p.dst.size();
            Some((p.src.min.x + t.x * p.src.width(), p.src.min.y + t.y * p.src.height()))
        })));
        let turbo = self.turbo_on(ctx);
        let mut stage = lock(&self.stage);
        let mut fatal = false;
        if let Some(s) = &mut stage.session {
            s.paused = !playing;
            s.fast_forward = if turbo { self.settings.fast_forward } else { 1 };
            fatal = s.fatal;
            if let Some(shot) = &mut self.shot {
                if s.frames >= shot.frames && !shot.asked {
                    s.commands.push(Command::Screenshot(shot.out.clone()));
                    shot.asked = true;
                }
            }
        }
        drop(stage);
        if fatal {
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
                    ui.label(RichText::new(&title).size(22.0).color(WHITE));
                    ui.label(RichText::new(format!("{} · {engine}", platform.name())).small().color(MUTED));
                    ui.add_space(8.0);
                    match page {
                        MenuPage::Main => self.menu_main(ui, &paths, width),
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

    fn menu_main(&mut self, ui: &mut Ui, paths: &SavePaths, width: f32) {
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
            if button(if self.turbo { "Vitesse normale" } else { "Avance rapide" }) {
                self.turbo = !self.turbo;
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
        self.toasts.extend(new.into_iter().map(|t| (t, Instant::now())));
        self.toasts.retain(|(_, t)| t.elapsed() < Duration::from_secs(4));
        if !self.toasts.is_empty() {
            egui::Area::new(egui::Id::unique("messages")).order(egui::Order::Tooltip).anchor(Align2::CENTER_BOTTOM, vec2(0.0, -24.0)).interactable(false).show(ctx, |ui| {
                for (t, _) in &self.toasts {
                    egui::Frame::new().fill(WHITE).corner_radius(8.0).inner_margin(egui::Margin::symmetric(16, 10)).show(ui, |ui| {
                        ui.label(RichText::new(t).color(BLACK));
                    });
                }
            });
            ctx.request_repaint_after(Duration::from_millis(200));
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

impl eframe::App for App {
    fn raw_input_hook(&mut self, _ctx: &egui::Context, raw: &mut egui::RawInput) {
        self.input.poll();
        self.phone = self.sync.pad().take();
        self.input.set_phone(self.phone.mask, self.phone.pressed);
        if (self.view != View::Game || self.menu.is_some()) && self.waiting.is_none() {
            raw.events.extend(self.input.navigation());
        }
    }

    fn ui(&mut self, ui: &mut Ui, _frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        if ctx.input(|i| i.key_pressed(Key::F11)) {
            self.settings.fullscreen = !self.settings.fullscreen;
            ctx.send_viewport_cmd(egui::ViewportCommand::Fullscreen(self.settings.fullscreen));
            self.settings.save(&self.root);
        }
        self.capture_binding(&ctx);
        let dropped = ctx.input(|i| i.raw.dropped_files.first().map(|f| f.path().to_path_buf()));
        if let (Some(p), true) = (dropped, self.view != View::Game) {
            self.play_path(&p);
        }

        if self.view == View::Game {
            egui::CentralPanel::no_frame().show(ui, |ui| {
                ui.painter().rect_filled(ui.max_rect(), 0.0, BLACK);
                self.game_view(ui);
                self.finish_closing(ui);
            });
        } else {
            let back = ctx.input(|i| i.key_pressed(Key::Escape)) || self.input.was_pressed("East");
            if back && self.waiting.is_none() && self.error.is_none() {
                self.view = View::Home;
            }
            let frame = egui::Frame::new().fill(BLACK).inner_margin(egui::Margin::symmetric(28, 20));
            egui::CentralPanel::default().frame(frame).show(ui, |ui| {
                self.finish_closing(ui);
                match self.view {
                    View::Settings(tab) => self.settings_view(ui, tab),
                    _ => self.home(ui),
                }
            });
            // Les manettes n'envoient pas d'événement à la fenêtre : on les relit régulièrement.
            ctx.request_repaint_after(Duration::from_millis(if self.input.names().is_empty() && self.phone.mask == 0 { 1000 } else { 16 }));
        }
        self.sync_events();
        self.overlays(&ctx);
        self.sync.pad().set_status(match &lock(&self.stage).session {
            Some(s) if self.view == View::Game => pad::Status { platform: Some(s.game.platform), menu: self.menu.is_some(), turbo: self.turbo, title: s.game.title.clone() },
            _ => Default::default(),
        });
        // La partie n'est vraiment finie qu'une fois sa dernière sauvegarde écrite
        self.sync.set_running(lock(&self.stage).session.as_ref().map(|s| s.paths.sav()).as_deref());

        if let Some(shot) = &self.shot {
            if shot.asked && shot.out.is_file() {
                ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            } else if self.error.is_some() || self.view != View::Game || self.started.elapsed() > Duration::from_secs(120) {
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
