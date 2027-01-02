//! Mode ReBoy, comme sur le téléphone : carrousel de cartouches, dock, bibliothèque, menus et profils.
//! Tout se fait à la souris, au clavier, à la manette ou avec le téléphone.

use super::*;
use crate::background;
use crate::saves;
use crate::settings::{Background, Profile};
use crate::wallpaper::{self, Player, Thumbs};
use eframe::egui::{Id, Modal, Painter, Shape};

#[derive(Clone, Copy, PartialEq)]
pub(super) enum Sort {
    Name,
    Recent,
    Favorites,
}

#[derive(Clone, PartialEq)]
pub(super) enum Overlay {
    /// Menu principal, à gauche.
    Side,
    /// Menu rapide, à droite.
    Quick,
    Detail(Game),
    /// Le jeu a une sauvegarde sous un autre profil : lequel jouer ?
    AskProfile(Game, Vec<String>),
}

/// État de l'accueil.
pub(super) struct Home {
    /// Jeu au centre du carrousel, par sa clé.
    selected: Option<String>,
    /// Position affichée, qui rejoint celle du jeu choisi.
    pos: f32,
    /// Icône choisie dans le dock ; `None` = le carrousel.
    dock: Option<usize>,
    pub overlay: Option<Overlay>,
    pub intro: Option<Instant>,
    platform: Platform,
    sort: Sort,
    wallpaper: Option<Player>,
    thumbs: Thumbs,
    new_profile: String,
}

impl Home {
    pub fn new(intro: bool) -> Home {
        Home {
            selected: None,
            pos: 0.0,
            dock: None,
            overlay: None,
            intro: intro.then(Instant::now),
            platform: Platform::Gba,
            sort: Sort::Name,
            wallpaper: None,
            thumbs: Thumbs::default(),
            new_profile: String::new(),
        }
    }

    /// Le carrousel revient sur le dernier jeu lancé.
    pub fn reset(&mut self) {
        self.selected = None;
        self.dock = None;
        self.pos = 0.0;
    }
}

/// Ce que demandent clavier, manette et téléphone dans les menus.
#[derive(Default)]
pub(super) struct Nav {
    left: bool,
    right: bool,
    up: bool,
    down: bool,
    ok: bool,
    pub back: bool,
    options: bool,
    jump: i32,
    menu: bool,
    quick: bool,
}

const DOCK: [(&str, &str); 6] = [("☰", "Bibliothèque"), ("👤", "Profils"), ("📱", "Téléphone"), ("⚡", "Menu rapide"), ("⚙", "Paramètres"), ("🗙", "Quitter")];

/// Derniers jeux lancés d'abord, puis par nom.
fn carousel(games: &[Game], settings: &Settings) -> Vec<Game> {
    let mut list = games.to_vec();
    list.sort_by_key(|g| (std::cmp::Reverse(settings.games.get(&g.key()).map_or(0, |m| m.last_played)), g.label().to_lowercase()));
    list
}

fn play_time(seconds: u64) -> String {
    match seconds / 60 {
        0 if seconds == 0 => "Jamais joué".into(),
        m if m < 60 => format!("{m} min"),
        m => format!("{} h {:02}", m / 60, m % 60),
    }
}

impl App {
    pub(super) fn nav(&self, ctx: &egui::Context) -> Nav {
        // Un champ de texte garde ses touches
        let typing = ctx.text_edit_focused();
        let key = |k| !typing && ctx.input(|i| i.key_pressed(k));
        let pad = |n| self.input.was_pressed(n);
        Nav {
            left: key(Key::ArrowLeft),
            right: key(Key::ArrowRight),
            up: key(Key::ArrowUp),
            down: key(Key::ArrowDown),
            ok: key(Key::Enter) || key(Key::Space),
            back: ctx.input(|i| i.key_pressed(Key::Escape)) || pad("East"),
            options: key(Key::E) || pad("North") || pad("West"),
            jump: (key(Key::PageDown) || pad("RightTrigger")) as i32 - (key(Key::PageUp) || pad("LeftTrigger")) as i32,
            menu: key(Key::F1) || pad("Start"),
            quick: key(Key::F2) || pad("Select"),
        }
    }

    pub(super) fn paint_background(&mut self, ui: &Ui, rect: Rect) {
        if self.settings.background == Background::Image {
            if let Some(path) = self.settings.background_image.clone() {
                if self.home.wallpaper.as_ref().is_none_or(|p| p.path != path) {
                    self.home.wallpaper = Some(Player::new(path));
                }
            }
            if let Some(e) = self.home.wallpaper.as_mut().and_then(|p| p.update(ui.ctx())) {
                self.toasts.push((format!("Fond illisible : {e}"), Instant::now()));
            }
        } else {
            self.home.wallpaper = None;
        }
        let image = self.home.wallpaper.as_ref().and_then(|p| Some((p.texture.as_ref()?, p.is_still())));
        background::paint(ui.painter(), rect, self.settings.background, image, ui.input(|i| i.time));
    }

    /// Accueil et bibliothèque, avec leurs menus.
    pub(super) fn reboy_mode(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let full = ui.max_rect();
        let nav = self.nav(&ctx);
        if let Some(start) = self.home.intro {
            let skip = nav.ok || nav.back || ctx.input(|i| i.pointer.any_pressed());
            if skip || !background::intro(ui.painter(), full, start.elapsed().as_secs_f32()) {
                self.home.intro = None;
            }
            return;
        }
        // Un menu ouvert reçoit seul les touches
        let active = self.home.overlay.is_none() && self.error.is_none();
        let nav = if active {
            if nav.menu {
                self.open(Overlay::Side);
            } else if nav.quick {
                self.open(Overlay::Quick);
            } else if nav.back {
                if self.view == View::Library { self.go(View::Home) } else { self.open(Overlay::Side) }
            }
            nav
        } else {
            let close = nav.back || (nav.menu && self.home.overlay == Some(Overlay::Side)) || (nav.quick && self.home.overlay == Some(Overlay::Quick));
            if close && self.error.is_none() {
                self.home.overlay = None;
            }
            Nav::default()
        };

        self.paint_background(ui, full);
        let top = Rect::from_min_size(full.min, vec2(full.width(), 66.0));
        let hints = Rect::from_min_max(pos2(full.left(), full.bottom() - 40.0), full.max);
        let body = Rect::from_min_max(top.left_bottom(), hints.right_top());
        if self.view == View::Library {
            ui.scope_builder(egui::UiBuilder::new().max_rect(body.shrink2(vec2(32.0, 0.0))), |ui| self.library(ui, &nav));
        } else {
            self.carousel(ui, body, &nav);
        }
        self.top_bar(ui, top);
        self.hints(ui, hints);
        self.show_overlay(&ctx);
    }

    fn open(&mut self, o: Overlay) {
        self.home.overlay = Some(o);
        self.focus_first = true;
    }

    pub(super) fn go(&mut self, v: View) {
        self.view = v;
        self.home.overlay = None;
        self.focus_first = true;
        if self.view == View::Home {
            self.rescan();
        }
    }

    fn top_bar(&mut self, ui: &mut Ui, rect: Rect) {
        let left = rect.shrink2(vec2(24.0, 12.0));
        ui.scope_builder(egui::UiBuilder::new().max_rect(left).layout(Layout::left_to_right(Align::Center)), |ui| {
            if w::logo(ui, 38.0).on_hover_text("Menu principal").clicked() {
                self.open(Overlay::Side);
            }
            ui.add_space(6.0);
            let title = if self.view == View::Library { "Bibliothèque" } else { "Accueil" };
            ui.label(RichText::new(title).size(22.0).color(WHITE));
            if self.scan.is_some() {
                ui.label(RichText::new("Recherche des jeux…").small().color(MUTED));
            }
        });
        ui.scope_builder(egui::UiBuilder::new().max_rect(left).layout(Layout::right_to_left(Align::Center)), |ui| {
            ui.label(RichText::new(&self.settings.profile).color(WHITE));
            if w::avatar(ui, self.avatar(&self.settings.profile), 32.0).on_hover_text("Changer de profil").clicked() {
                self.go(View::Settings(Tab::Profiles));
            }
            ui.add_space(6.0);
            ui.label(RichText::new(chrono::Local::now().format("%H:%M").to_string()).size(17.0).color(WHITE));
            if let Some(n) = self.sync.pad().connected() {
                ui.label(RichText::new("📱").size(18.0)).on_hover_text(format!("{n} sert de manette"));
            }
            if let Some(n) = self.input.names().first() {
                ui.label(RichText::new("🎮").size(20.0)).on_hover_text(n);
            }
        });
    }

    fn hints(&self, ui: &Ui, rect: Rect) {
        let pad = !self.input.names().is_empty() || self.sync.pad().connected().is_some();
        let library = self.view == View::Library;
        let list: &[(&str, &str, &str)] = if library {
            &[("Entrée", "A", "Choisir"), ("Pg préc./suiv.", "L/R", "Console"), ("Échap", "B", "Retour"), ("F1", "START", "Menu"), ("F2", "SELECT", "Menu rapide")]
        } else {
            &[("Entrée", "A", "Jouer"), ("E", "Y", "Options"), ("Pg préc./suiv.", "L/R", "Sauter 5 jeux"), ("F1", "START", "Menu"), ("F2", "SELECT", "Menu rapide")]
        };
        let p = ui.painter();
        let mut x = rect.right() - 24.0;
        for (key, button, text) in list.iter().rev() {
            let t = p.layout_no_wrap(text.to_string(), FontId::proportional(13.0), WHITE);
            let k = p.layout_no_wrap(if pad { button } else { key }.to_string(), FontId::proportional(12.0), BLACK);
            x -= t.size().x;
            p.galley(pos2(x, rect.center().y - t.size().y / 2.0), t, WHITE);
            let cap = Rect::from_min_size(pos2(x - 6.0 - k.size().x - 16.0, rect.center().y - 10.0), vec2(k.size().x + 16.0, 20.0));
            p.rect_filled(cap, 10.0, WHITE);
            p.galley(cap.center() - k.size() / 2.0, k, BLACK);
            x = cap.left() - 20.0;
        }
    }

    // ---------- Accueil ----------

    fn carousel(&mut self, ui: &mut Ui, rect: Rect, nav: &Nav) {
        let list = carousel(&self.games, &self.settings);
        let dock = Rect::from_min_max(pos2(rect.left(), rect.bottom() - 92.0), rect.max);
        let title = Rect::from_min_max(pos2(rect.left(), dock.top() - 84.0), dock.right_top());
        let area = Rect::from_min_max(rect.min, title.right_top());
        if list.is_empty() {
            self.home.dock.get_or_insert(0);
            self.empty(ui, Rect::from_min_max(area.min, title.max));
        } else {
            let max = list.len() - 1;
            let mut sel = self.home.selected.as_ref().and_then(|k| list.iter().position(|g| g.key() == *k)).unwrap_or(0);
            if self.home.dock.is_none() {
                sel = if nav.left { sel.saturating_sub(1) } else if nav.right { (sel + 1).min(max) } else { sel };
            }
            let wheel = ui.input(|i| i.events.iter().map(|e| match e {
                egui::Event::MouseWheel { delta, .. } => -(delta.x + delta.y).signum() as i64,
                _ => 0,
            }).sum::<i64>()) * self.home.overlay.is_none() as i64;
            sel = (sel as i64 + wheel + nav.jump as i64 * 5).clamp(0, max as i64) as usize;

            let dt = ui.input(|i| i.stable_dt).min(0.1);
            let gap = sel as f32 - self.home.pos;
            self.home.pos = if gap.abs() < 0.002 { sel as f32 } else { self.home.pos + gap * (1.0 - (-dt * 13.0).exp()) };
            let pos = self.home.pos;

            if let Some(t) = self.covers.backdrop(&list[sel].key()) {
                let mut p = ui.painter().clone();
                p.set_opacity(0.22);
                background::cover(&p, ui.max_rect(), &t, 1.0);
            }
            let width = (area.height() / 1.3).min(area.width() * 0.62).clamp(90.0, 320.0);
            let pulse = 0.775 + 0.225 * (ui.input(|i| i.time) * 2.24).sin() as f32;
            let last = list.first().filter(|g| self.settings.games.get(&g.key()).is_some_and(|m| m.last_played > 0)).map(Game::key);
            // Les plus loin d'abord : le jeu choisi passe devant
            let mut shown: Vec<usize> = (0..list.len()).filter(|i| (*i as f32 - pos).abs() < 5.0).collect();
            shown.sort_by(|a, b| (*b as f32 - pos).abs().total_cmp(&(*a as f32 - pos).abs()));
            let mut clicked = None;
            let mut options = nav.options.then(|| list[sel].clone());
            for i in shown {
                let g = &list[i];
                let off = i as f32 - pos;
                let dist = off.abs();
                let near = dist.min(1.0);
                let scale = 1.0 - 0.2 * near - (dist.min(2.0) - near) * 0.06;
                let center = area.center() + vec2(off * (width * 0.92 + 4.0), near * 14.0);
                let size = w::cartridge_size(width * scale);
                let card = Rect::from_center_size(center, size);
                if !card.intersects(area) {
                    continue;
                }
                let focused = self.home.dock.is_none();
                if near < 1.0 {
                    glow(ui.painter(), center, size.y * 0.85, 0.22 * (1.0 - near) * if focused { pulse } else { 0.5 });
                }
                let r = ui.interact(card.intersect(area), Id::unique(("cartouche", g.key())), Sense::CLICK).on_hover_cursor(egui::CursorIcon::PointingHand);
                if r.clicked() {
                    clicked = Some(i);
                }
                if r.secondary_clicked() || r.long_touched() {
                    options = Some(g.clone());
                }
                let mut p = ui.painter().clone();
                p.set_opacity(1.0 - 0.58 * near);
                let cover = self.covers.get(ui.ctx(), g, self.settings.online_covers);
                let highlight = if i == sel { if focused { 1.0 } else { 0.6 } } else { 0.0 };
                let favorite = self.settings.games.get(&g.key()).is_some_and(|m| m.favorite);
                let badge = (last.as_ref() == Some(&g.key())).then_some("REPRENDRE");
                w::cartridge(&p, card, g.label(), g.platform.name(), cover.as_ref(), highlight, badge, favorite);
            }
            let mut launch = nav.ok && self.home.dock.is_none();
            if let Some(i) = clicked {
                launch |= i == sel;
                sel = i;
                self.home.dock = None;
            }
            self.home.selected = Some(list[sel].key());
            self.title(ui.painter(), title, &list[sel], sel, list.len());
            if let Some(g) = options {
                self.open(Overlay::Detail(g));
            } else if launch {
                self.play(&list[sel]);
            }
            if nav.down {
                self.home.dock.get_or_insert(0);
            } else if nav.up {
                self.home.dock = None;
            }
        }
        self.dock(ui, dock, nav);
    }

    fn title(&self, p: &Painter, rect: Rect, g: &Game, sel: usize, count: usize) {
        let t = w::one_line(p, g.label(), FontId::proportional(25.0), WHITE, rect.width() - 64.0);
        p.galley(pos2(rect.center().x - t.size().x / 2.0, rect.top()), t, WHITE);
        let time = p.layout_no_wrap(play_time(self.settings.games.get(&g.key()).map_or(0, |m| m.play_seconds)), FontId::proportional(13.0), MUTED);
        let chip = w::chip_size(p, g.platform.name(), 11.0);
        let x = rect.center().x - (chip.x + 10.0 + time.size().x) / 2.0;
        let y = rect.top() + 46.0;
        w::chip(p, pos2(x, y - chip.y / 2.0), g.platform.name(), 11.0);
        p.galley(pos2(x + chip.x + 10.0, y - time.size().y / 2.0), time, MUTED);
        // Petits cubes : position dans la liste
        const MAX: usize = 15;
        if count > 1 {
            let start = sel.saturating_sub(MAX / 2).min(count.saturating_sub(MAX));
            let n = count.min(MAX);
            let mut x = rect.center().x - ((n - 1) as f32 * 13.0 + 22.0) / 2.0;
            for i in start..start + n {
                let width = if i == sel { 22.0 } else { 7.0 };
                p.rect_filled(Rect::from_min_size(pos2(x, rect.top() + 66.0), vec2(width, 7.0)), 1.0, if i == sel { WHITE } else { LINE });
                x += width + 6.0;
            }
        }
    }

    fn empty(&mut self, ui: &mut Ui, rect: Rect) {
        let size = vec2(180.0, 230.0).min(rect.size() * 0.55);
        let card = Rect::from_center_size(rect.center() - vec2(0.0, 40.0), size);
        let r = ui.interact(card, Id::unique("aucun-jeu"), Sense::CLICK).on_hover_cursor(egui::CursorIcon::PointingHand);
        let pulse = 0.65 + 0.35 * (ui.input(|i| i.time) * 2.6).sin() as f32;
        let p = ui.painter();
        p.add(Shape::closed_line(w::cartridge_outline(card, 22.0, 12.0), Stroke::new(2.0, WHITE.gamma_multiply(pulse))));
        p.text(card.center(), Align2::CENTER_CENTER, "+", FontId::proportional(64.0), WHITE);
        let text = if self.scan.is_some() {
            "Recherche des jeux…".to_string()
        } else if self.settings.folders.is_empty() {
            "Choisis le dossier où sont tes jeux. GBA, GBC, NDS, 3DS, N64, RPG Maker et Wii U peuvent être mélangés.".to_string()
        } else {
            let mut lines = vec!["Aucun jeu trouvé dans les dossiers choisis. Ajoute un autre dossier.".to_string()];
            lines.extend(self.scan_notes.iter().cloned());
            lines.join("\n")
        };
        let mut job = egui::text::LayoutJob::simple(text, FontId::proportional(15.0), MUTED, (rect.width() - 48.0).max(200.0));
        job.halign = Align::Center;
        let g = p.layout_job(job);
        p.galley(card.center_bottom() + vec2(0.0, 18.0), g, MUTED);
        if r.clicked() {
            self.pick_folder();
        }
    }

    fn dock(&mut self, ui: &mut Ui, rect: Rect, nav: &Nav) {
        let mut chosen = None;
        if let Some(i) = &mut self.home.dock {
            // Première image après être descendu : la flèche a déjà servi
            if nav.left {
                *i = i.saturating_sub(1);
            } else if nav.right {
                *i = (*i + 1).min(DOCK.len() - 1);
            }
            if nav.ok {
                chosen = Some(*i);
            }
        }
        let step = 68.0;
        let x0 = rect.center().x - step * (DOCK.len() - 1) as f32 / 2.0;
        for (i, (icon, name)) in DOCK.iter().enumerate() {
            let base = Rect::from_center_size(pos2(x0 + i as f32 * step, rect.top() + 34.0), vec2(50.0, 50.0));
            let r = ui.interact(base, Id::unique(("dock", i)), Sense::CLICK).on_hover_cursor(egui::CursorIcon::PointingHand);
            let t = ui.ctx().animate_bool_with_time(r.id, self.home.dock == Some(i) || r.hovered(), 0.12);
            let cube = Rect::from_center_size(base.center() - vec2(0.0, 6.0 * t), base.size() * (1.0 + 0.14 * t));
            let p = ui.painter();
            p.rect(cube, 14.0, Color32::from_gray((26.0 + 229.0 * t) as u8).gamma_multiply(0.6 + 0.4 * t), Stroke::new(1.0, LINE), egui::StrokeKind::Inside);
            p.text(cube.center(), Align2::CENTER_CENTER, icon, FontId::proportional(23.0), if t > 0.5 { BLACK } else { WHITE });
            if t > 0.5 {
                p.text(pos2(base.center().x, rect.top() + 76.0), Align2::CENTER_CENTER, name, FontId::proportional(12.5), WHITE);
            }
            if r.clicked() {
                chosen = Some(i);
            }
        }
        match chosen {
            Some(0) => self.go(View::Library),
            Some(1) => self.go(View::Settings(Tab::Profiles)),
            Some(2) => self.go(View::Settings(Tab::Phone)),
            Some(3) => self.open(Overlay::Quick),
            Some(4) => self.go(View::Settings(Tab::Games)),
            Some(_) => ui.ctx().send_viewport_cmd(egui::ViewportCommand::Close),
            None => {}
        }
    }

    // ---------- Bibliothèque ----------

    fn library(&mut self, ui: &mut Ui, nav: &Nav) {
        if nav.jump != 0 {
            let n = Platform::ALL.len() as i32;
            let i = Platform::ALL.iter().position(|p| *p == self.home.platform).unwrap_or(0) as i32;
            self.home.platform = Platform::ALL[(i + nav.jump).rem_euclid(n) as usize];
            self.focus_first = true;
        }
        let pill = |ui: &mut Ui, text: String, on: bool| {
            let r = ui.add(egui::Button::new(RichText::new(text).color(if on { BLACK } else { WHITE })).fill(if on { WHITE } else { BLACK }).corner_radius(18.0));
            w::focus_ring(ui, &r);
            r.clicked()
        };
        ui.horizontal(|ui| {
            for p in Platform::ALL {
                let n = self.games.iter().filter(|g| g.platform == p).count();
                if pill(ui, format!("{}  {n}", p.name()), p == self.home.platform) {
                    self.home.platform = p;
                }
            }
            ui.separator();
            for (s, name) in [(Sort::Name, "Nom"), (Sort::Recent, "Récents"), (Sort::Favorites, "Favoris")] {
                if pill(ui, name.into(), s == self.home.sort) {
                    self.home.sort = s;
                }
            }
            ui.separator();
            if pill(ui, "Ajouter un dossier".into(), false) {
                self.pick_folder();
            }
            if pill(ui, "Actualiser".into(), false) {
                self.announce_scan = true;
                self.rescan();
            }
        });
        ui.add_space(8.0);
        let meta = |g: &Game| self.settings.games.get(&g.key()).copied().unwrap_or_default();
        let mut list: Vec<Game> = self.games.iter().filter(|g| g.platform == self.home.platform).cloned().collect();
        match self.home.sort {
            Sort::Name => {}
            Sort::Recent => list.sort_by_key(|g| std::cmp::Reverse(meta(g).last_played)),
            Sort::Favorites => list.retain(|g| meta(g).favorite),
        }
        if list.is_empty() {
            ui.label(RichText::new(if self.home.sort == Sort::Favorites { "Aucun favori pour cette console." } else { "Aucun jeu pour cette console dans les dossiers choisis." }).color(MUTED));
            return;
        }
        let mut open = None;
        egui::ScrollArea::vertical().id_salt(("biblio", self.home.platform)).auto_shrink(false).show(ui, |ui| {
            ui.add_space(6.0);
            ui.horizontal_wrapped(|ui| {
                ui.spacing_mut().item_spacing = vec2(18.0, 18.0);
                for g in &list {
                    let card = w::cartridge_size(140.0);
                    let (rect, r) = ui.allocate_exact_size(card + vec2(0.0, 24.0), Sense::click());
                    if std::mem::take(&mut self.focus_first) {
                        r.request_focus();
                    }
                    if r.has_focus() {
                        r.scroll_to_me(None);
                    }
                    if ui.is_rect_visible(rect) {
                        let lit = r.has_focus() || r.hovered();
                        let cover = self.covers.get(ui.ctx(), g, self.settings.online_covers);
                        let art = Rect::from_min_size(rect.min, card);
                        w::cartridge(ui.painter(), art, g.label(), g.platform.name(), cover.as_ref(), lit as u8 as f32, None, meta(g).favorite);
                        let t = w::one_line(ui.painter(), g.label(), FontId::proportional(13.5), WHITE, card.x);
                        ui.painter().galley(pos2(rect.left(), art.bottom() + 5.0), t, WHITE);
                    }
                    if r.on_hover_cursor(egui::CursorIcon::PointingHand).clicked() {
                        open = Some(g.clone());
                    }
                }
            });
            ui.add_space(12.0);
        });
        if let Some(g) = open {
            self.open(Overlay::Detail(g));
        }
    }

    // ---------- Menus ----------

    fn show_overlay(&mut self, ctx: &egui::Context) {
        let Some(overlay) = self.home.overlay.clone() else { return };
        let screen = ctx.content_rect();
        let (align, width, full) = match overlay {
            Overlay::Side => (Align2::LEFT_TOP, 300.0, true),
            Overlay::Quick => (Align2::RIGHT_TOP, 360.0, true),
            _ => (Align2::CENTER_CENTER, 560.0, false),
        };
        let margin = 22.0;
        let width = (screen.width() - 60.0).min(width);
        let id = Id::unique("menu-accueil").with(std::mem::discriminant(&overlay));
        let frame = egui::Frame::new().fill(if full { Color32::from_black_alpha(242) } else { SURFACE }).inner_margin(margin).corner_radius(if full { 0.0 } else { 16.0 });
        let r = Modal::new(id).area(Modal::default_area(id).anchor(align, vec2(0.0, 0.0))).frame(frame).backdrop_color(Color32::from_black_alpha(if full { 90 } else { 205 })).show(ctx, |ui| {
            ui.set_width(width);
            let height = screen.height() - 2.0 * margin - if full { 0.0 } else { 40.0 };
            if full {
                ui.set_min_height(height);
            }
            egui::ScrollArea::vertical().max_height(height).min_scrolled_height(height).auto_shrink([false, !full]).show(ui, |ui| match overlay {
                Overlay::Side => self.side_menu(ui),
                Overlay::Quick => self.quick_menu(ui),
                Overlay::Detail(g) => self.detail(ui, &g),
                Overlay::AskProfile(g, names) => self.ask_profile(ui, &g, names),
            });
        });
        if r.backdrop_response.clicked() {
            self.home.overlay = None;
        }
    }

    fn item(&mut self, ui: &mut Ui, icon: &str, text: &str, selected: bool) -> bool {
        let r = w::menu_item(ui, icon, text, selected);
        if std::mem::take(&mut self.focus_first) {
            r.request_focus();
        }
        r.clicked()
    }

    fn side_menu(&mut self, ui: &mut Ui) {
        ui.horizontal(|ui| {
            w::logo(ui, 44.0);
            ui.add_space(4.0);
            ui.label(RichText::new("REBOY").font(w::mono(24.0)).color(WHITE));
        });
        ui.add_space(18.0);
        let library = self.view == View::Library;
        if self.item(ui, "🏠", "Accueil", !library) {
            self.go(View::Home);
        }
        for (icon, text, on, to) in [
            ("☰", "Bibliothèque", library, View::Library),
            ("⚙", "Paramètres", false, View::Settings(Tab::General)),
            ("👤", "Profils", false, View::Settings(Tab::Profiles)),
            ("🎨", "Fonds et apparence", false, View::Settings(Tab::Look)),
            ("📱", "Téléphone (ReboyRemote)", false, View::Settings(Tab::Phone)),
        ] {
            if self.item(ui, icon, text, on) {
                self.go(to);
            }
        }
        ui.add_space(16.0);
        if self.item(ui, "⛶", if self.settings.fullscreen { "Quitter le plein écran" } else { "Plein écran" }, false) {
            self.toggle_fullscreen(ui.ctx());
            self.home.overlay = None;
        }
        if self.item(ui, "🗙", "Quitter ReBoy", false) {
            ui.ctx().send_viewport_cmd(egui::ViewportCommand::Close);
        }
    }

    fn quick_menu(&mut self, ui: &mut Ui) {
        ui.label(RichText::new("Menu rapide").size(22.0).color(WHITE));
        ui.add_space(12.0);
        let mut changed = false;
        ui.label(RichText::new("Volume").color(MUTED));
        ui.horizontal(|ui| {
            for (i, (text, d)) in [("−", -10), ("+", 10)].into_iter().enumerate() {
                let r = ui.add_sized(vec2(54.0, 38.0), egui::Button::new(RichText::new(text).size(20.0)));
                w::focus_ring(ui, &r);
                if std::mem::take(&mut self.focus_first) {
                    r.request_focus();
                }
                if r.clicked() {
                    self.settings.volume = (self.settings.volume as i32 + d).clamp(0, 100) as u32;
                    changed = true;
                }
                if i == 0 {
                    ui.add_sized(vec2(70.0, 38.0), egui::Label::new(RichText::new(format!("{} %", self.settings.volume)).size(17.0)));
                }
            }
        });
        ui.add_space(8.0);
        changed |= w::stacked_toggle(ui, "Son coupé", &mut self.settings.muted);
        changed |= w::stacked_toggle(ui, "Images par seconde", &mut self.settings.show_fps);
        ui.label(RichText::new("Fond").color(MUTED));
        changed |= self.background_choice(ui);
        if changed {
            self.changed();
        }
    }

    /// Vignettes des fonds, animées comme en grand pour ceux de ReBoy.
    fn background_choice(&mut self, ui: &mut Ui) -> bool {
        let old = (self.settings.background, self.settings.background_image.clone());
        let time = ui.input(|i| i.time);
        ui.horizontal_wrapped(|ui| {
            ui.spacing_mut().item_spacing = vec2(12.0, 12.0);
            for b in Background::BUILT_IN {
                let (r, art) = tile(ui, b.label(), self.settings.background == b);
                background::paint(&ui.painter().with_clip_rect(art.intersect(ui.clip_rect())), art, b, None, time);
                if r.clicked() {
                    self.settings.background = b;
                }
            }
            for path in self.settings.wallpapers.clone() {
                let name = path.file_stem().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
                let on = self.settings.background == Background::Image && self.settings.background_image.as_ref() == Some(&path);
                let (r, art) = tile(ui, &name, on);
                if let Some(t) = self.home.thumbs.get(ui.ctx(), &path) {
                    background::cover(ui.painter(), art, &t, 1.0);
                }
                if r.clicked() {
                    self.settings.background = Background::Image;
                    self.settings.background_image = Some(path);
                }
            }
            let (r, art) = tile(ui, "Ajouter…", false);
            ui.painter().text(art.center(), Align2::CENTER_CENTER, "+", FontId::proportional(34.0), WHITE);
            if r.on_hover_text("Image, GIF animé ou vidéo").clicked() {
                if let Some(f) = pick_wallpaper() {
                    if !self.settings.wallpapers.contains(&f) {
                        self.settings.wallpapers.push(f.clone());
                    }
                    self.settings.background = Background::Image;
                    self.settings.background_image = Some(f);
                }
            }
        });
        old != (self.settings.background, self.settings.background_image.clone())
    }

    pub(super) fn look_tab(&mut self, ui: &mut Ui) {
        ui.label(RichText::new("Fond d'écran").color(MUTED));
        let mut changed = self.background_choice(ui);
        ui.label(RichText::new("« Ajouter » accepte une image, un GIF animé ou une vidéo (elle tourne en boucle, sans le son).").small().color(MUTED));
        if self.settings.background == Background::Image {
            let r = ui.button("Retirer ce fond de la liste");
            w::focus_ring(ui, &r);
            if r.on_hover_text("Le fichier reste sur ton PC").clicked() {
                if let Some(f) = self.settings.background_image.take() {
                    self.settings.wallpapers.retain(|p| *p != f);
                }
                self.settings.background = Background::default();
                changed = true;
            }
        }
        ui.add_space(10.0);
        changed |= w::toggle(ui, "Jaquettes en ligne", &mut self.settings.online_covers);
        ui.label(RichText::new("Pour mettre ta propre jaquette, ouvre les options d'un jeu (E, Y ou clic droit).").small().color(MUTED));
        ui.add_space(10.0);
        changed |= w::toggle(ui, "Images par seconde", &mut self.settings.show_fps);
        let mut full = self.settings.fullscreen;
        if w::toggle(ui, "Plein écran (F11)", &mut full) {
            self.toggle_fullscreen(ui.ctx());
        }
        if changed {
            self.changed();
        }
    }

    // ---------- Fiche d'un jeu ----------

    fn detail(&mut self, ui: &mut Ui, g: &Game) {
        let paths = SavePaths::new(&self.root, g, &self.settings.profile);
        let meta = self.settings.games.get(&g.key()).copied().unwrap_or_default();
        let saved = paths.saved_at();
        let (rpgm, n3ds, wii_u) = (g.platform == Platform::Rpgm, g.platform == Platform::N3ds, g.platform == Platform::WiiU);
        // Un seul fichier de sauvegarde, que ReBoy sait remplacer
        let cartridge = !rpgm && !n3ds && !wii_u;
        ui.horizontal(|ui| {
            let (rect, _) = ui.allocate_exact_size(vec2(116.0, 116.0), Sense::hover());
            ui.painter().rect_filled(rect, 8.0, BLACK);
            let cover = self.covers.get(ui.ctx(), g, self.settings.online_covers);
            w::cover_art(ui, rect, g.label(), "", cover.as_ref());
            ui.vertical(|ui| {
                ui.add(egui::Label::new(RichText::new(g.label()).size(21.0).color(WHITE)).wrap());
                let save = saved.map_or("aucune sauvegarde".into(), |t| chrono::DateTime::<chrono::Local>::from(t).format("sauvegarde du %d/%m/%Y à %H:%M").to_string());
                let save = if wii_u { "sauvegardes gardées dans sa propre Wii U".into() } else { save };
                for t in [format!("{} · {}", g.platform.name(), play_time(meta.play_seconds)), if n3ds { format!("Tous les profils : {save}") } else { format!("Profil {} : {save}", self.settings.profile) }] {
                    ui.label(RichText::new(t).small().color(MUTED));
                }
                ui.add(egui::Label::new(RichText::new(g.path.display().to_string()).small().color(MUTED)).truncate());
            });
        });
        ui.add_space(8.0);
        if self.item(ui, "▶", "Jouer", false) {
            self.home.overlay = None;
            self.play(g);
            return;
        }
        if self.item(ui, if meta.favorite { "★" } else { "☆" }, if meta.favorite { "Retirer des favoris" } else { "Ajouter aux favoris" }, false) {
            self.settings.games.entry(g.key()).or_default().favorite = !meta.favorite;
            self.settings.save(&self.root);
        }
        if self.item(ui, "🖼", "Changer la jaquette", false) {
            if let Some(f) = pick_image() {
                if let Err(e) = self.covers.set(g, &f) {
                    self.toasts.push((format!("Jaquette impossible : {e}"), Instant::now()));
                }
            }
        }
        if rpgm {
            self.rpgm_saves(ui, g, &paths);
        }
        if wii_u && paths.game_dir().is_dir() && self.item(ui, "📁", "Ouvrir le dossier des sauvegardes", false) {
            open_folder(&paths.game_dir());
        }
        // Sauvegarde laissée à côté du jeu par un autre émulateur
        let beside = g.path.with_extension("sav");
        if n3ds {
            self.n3ds_saves(ui, &paths);
        }
        if cartridge && saved.is_none() && beside.is_file() && self.item(ui, "💾", "Reprendre la sauvegarde trouvée à côté du jeu", false) {
            self.import_save(&paths, &beside);
        }
        let text = if saved.is_some() { "Remplacer la sauvegarde par un fichier…" } else { "Importer une sauvegarde…" };
        if cartridge && self.item(ui, "📥", text, false) {
            if let Some(f) = rfd::FileDialog::new().set_title("Sauvegarde à importer").add_filter("Sauvegardes", &["sav", "dsv", "srm", "eep"]).pick_file() {
                self.import_save(&paths, &f);
            }
        }
        if cartridge && saved.is_some() && self.item(ui, "📤", "Exporter la sauvegarde…", false) {
            if let Some(f) = rfd::FileDialog::new().set_title("Exporter la sauvegarde").set_file_name(format!("{}.sav", paths.base)).save_file() {
                let text = match std::fs::copy(paths.sav(), &f) {
                    Ok(_) => format!("Sauvegarde exportée : {}", f.display()),
                    Err(e) => format!("Export impossible : {e}"),
                };
                self.toasts.push((text, Instant::now()));
            }
        }
        if self.item(ui, "⚙", &format!("Réglages {}", g.platform.name()), false) {
            self.go(View::Settings(Tab::Console(g.platform)));
        }
        if self.item(ui, "📁", "Ouvrir le dossier du jeu", false) {
            if let Some(dir) = g.path.parent() {
                open_folder(dir);
            }
        }
    }

    /// Un jeu RPG Maker a ses propres fichiers de sauvegarde, dont ceux faits avec son `Game.exe`.
    fn rpgm_saves(&mut self, ui: &mut Ui, g: &Game, paths: &SavePaths) {
        let files = if self.item(ui, "💾", "Reprendre la partie jouée avec Game.exe", false) {
            let found = crate::rpgm::windows_saves(&g.path);
            if found.is_empty() {
                self.toasts.push(("Aucune sauvegarde de ce jeu trouvée dans Windows".into(), Instant::now()));
            }
            found
        } else if self.item(ui, "📥", "Importer une sauvegarde…", false) {
            rfd::FileDialog::new().set_title("Sauvegarde à importer").add_filter("Sauvegardes RPG Maker", &["rxdata", "rvdata", "rvdata2"]).pick_file().into_iter().collect()
        } else {
            vec![]
        };
        if !files.is_empty() {
            let text = match paths.import_rpgm(&files) {
                Ok(()) => "Sauvegarde reprise. L'ancienne, s'il y en avait une, est gardée en .bak".into(),
                Err(e) => format!("Import impossible : {e}"),
            };
            self.toasts.push((text, Instant::now()));
        }
        if paths.game_dir().is_dir() && self.item(ui, "📁", "Ouvrir le dossier des sauvegardes", false) {
            open_folder(&paths.game_dir());
        }
    }

    /// Les jeux 3DS écrivent leurs sauvegardes dans une carte SD virtuelle, reprise en entier.
    fn n3ds_saves(&mut self, ui: &mut Ui, paths: &SavePaths) {
        if self.importing.is_none() && self.item(ui, "📥", "Importer les sauvegardes 3DS (dossier sdmc)…", false) {
            self.import_sdmc();
        }
        if let Some(dir) = paths.title_dir().filter(|d| d.is_dir()) {
            if self.item(ui, "📁", "Ouvrir le dossier de la sauvegarde", false) {
                open_folder(dir);
            }
        }
    }

    fn import_save(&mut self, paths: &SavePaths, file: &Path) {
        let text = match paths.import(file) {
            Ok(()) => "Sauvegarde importée. L'ancienne, s'il y en avait une, est gardée en .sav.bak".into(),
            Err(e) => format!("Import impossible : {e}"),
        };
        self.toasts.push((text, Instant::now()));
    }

    // ---------- Profils ----------

    fn ask_profile(&mut self, ui: &mut Ui, g: &Game, names: Vec<String>) {
        ui.label(RichText::new("Quelle sauvegarde veux-tu reprendre ?").size(20.0).color(WHITE));
        ui.label(RichText::new(format!("{} n'a pas encore de sauvegarde pour {}, mais ce profil n'est pas le seul :", g.label(), self.settings.profile)).color(MUTED));
        ui.add_space(8.0);
        for n in names {
            if self.item(ui, "💾", &format!("Continuer avec le profil {n}"), false) {
                self.use_profile(&n);
                self.home.overlay = None;
                self.start(g);
                return;
            }
        }
        if self.item(ui, "▶", &format!("Nouvelle partie avec {}", self.settings.profile), false) {
            self.home.overlay = None;
            self.start(g);
        }
    }

    pub(super) fn avatar(&self, name: &str) -> i64 {
        self.settings.profiles.iter().find(|p| p.name == name).map_or(1, |p| p.avatar)
    }

    pub(super) fn use_profile(&mut self, name: &str) {
        self.settings.profile = name.to_string();
        self.find_profiles();
        self.settings.save(&self.root);
    }

    /// Ajoute à la liste le profil actif et ceux des sauvegardes, dont celles du téléphone.
    pub(super) fn find_profiles(&mut self) {
        let mut names = vec![self.settings.profile.clone()];
        names.extend(saves::known_profiles(&self.root));
        for name in names {
            if !self.settings.profiles.iter().any(|p| p.name == name) {
                let avatar = self.settings.profiles.iter().map(|p| p.avatar).max().unwrap_or(0) + 1;
                self.settings.profiles.push(Profile { name, avatar });
            }
        }
    }

    pub(super) fn profiles_tab(&mut self, ui: &mut Ui) {
        ui.label("Chaque profil a ses propres sauvegardes. Utilise le même nom que sur ton téléphone pour les partager.");
        ui.add_space(8.0);
        let kept = saves::known_profiles(&self.root);
        for i in 0..self.settings.profiles.len() {
            let Some(p) = self.settings.profiles.get(i).cloned() else { break };
            let on = p.name == self.settings.profile;
            ui.horizontal(|ui| {
                if w::avatar(ui, p.avatar, 44.0).on_hover_text("Changer de motif").clicked() {
                    self.settings.profiles[i].avatar += 1;
                    self.settings.save(&self.root);
                }
                ui.add_sized(vec2(220.0, 44.0), egui::Label::new(RichText::new(&p.name).size(18.0).color(WHITE)).truncate());
                if on {
                    ui.label(RichText::new("Profil actif").color(MUTED));
                } else {
                    let r = ui.button("Utiliser");
                    w::focus_ring(ui, &r);
                    if r.clicked() {
                        self.use_profile(&p.name);
                    }
                    if !kept.contains(&p.name) {
                        let r = ui.button("Retirer");
                        w::focus_ring(ui, &r);
                        if r.clicked() {
                            self.settings.profiles.remove(i);
                            self.settings.save(&self.root);
                        }
                    }
                }
            });
        }
        ui.add_space(12.0);
        ui.horizontal(|ui| {
            ui.add(egui::TextEdit::singleline(&mut self.home.new_profile).hint_text("Nom du nouveau profil").desired_width(240.0).margin(vec2(10.0, 8.0)));
            let name = self.home.new_profile.trim().to_string();
            let r = ui.add_enabled(!name.is_empty(), egui::Button::new("Créer"));
            w::focus_ring(ui, &r);
            if r.clicked() {
                self.home.new_profile.clear();
                self.use_profile(&name);
            }
        });
    }
}

/// Halo blanc derrière le jeu choisi.
fn glow(p: &Painter, center: egui::Pos2, radius: f32, alpha: f32) {
    const N: u32 = 40;
    let mut m = egui::Mesh::default();
    m.colored_vertex(center, WHITE.gamma_multiply(alpha));
    for i in 0..N {
        m.colored_vertex(center + egui::Vec2::angled(i as f32 * std::f32::consts::TAU / N as f32) * radius, Color32::TRANSPARENT);
        m.add_triangle(0, i + 1, (i + 1) % N + 1);
    }
    p.add(Shape::mesh(m));
}

/// Case du choix d'un fond : la réponse au clic et la place de l'image.
fn tile(ui: &mut Ui, name: &str, on: bool) -> (egui::Response, Rect) {
    let (rect, r) = ui.allocate_exact_size(vec2(140.0, 100.0), Sense::click());
    let art = Rect::from_min_size(rect.min, vec2(140.0, 79.0));
    let p = ui.painter();
    p.rect_filled(art, 0.0, SURFACE_HIGH);
    let edge = if on { egui::Stroke::new(3.0, WHITE) } else { egui::Stroke::new(1.0, Color32::from_gray(if r.hovered() { 200 } else { 80 })) };
    p.rect_stroke(art, 0.0, edge, egui::StrokeKind::Outside);
    let text = w::one_line(p, name, FontId::proportional(13.0), if on { WHITE } else { MUTED }, 136.0);
    p.galley(pos2(rect.center().x - text.size().x / 2.0, art.bottom() + 5.0), text, WHITE);
    w::focus_ring(ui, &r);
    (r.on_hover_cursor(egui::CursorIcon::PointingHand), art)
}

fn pick_wallpaper() -> Option<PathBuf> {
    let all = [&wallpaper::IMAGES[..], &wallpaper::VIDEOS[..]].concat();
    rfd::FileDialog::new().set_title("Choisir un fond d'écran").add_filter("Images, GIF et vidéos", &all).pick_file()
}

fn pick_image() -> Option<PathBuf> {
    rfd::FileDialog::new().set_title("Choisir une image").add_filter("Images", &["png", "jpg", "jpeg"]).pick_file()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn last_played_comes_first() {
        let games: Vec<Game> = ["b.gba", "0001 - c.nds", "a.gbc"].iter().map(|f| Game::from_path(Path::new(f)).unwrap()).collect();
        let mut s = Settings::default();
        s.games.entry("0001 - c.nds".into()).or_default().last_played = 5;
        let order: Vec<String> = carousel(&games, &s).iter().map(|g| g.label().to_string()).collect();
        assert_eq!(order, ["c", "a", "b"]);
        assert_eq!(play_time(0), "Jamais joué");
        assert_eq!(play_time(3_720), "1 h 02");
    }
}
