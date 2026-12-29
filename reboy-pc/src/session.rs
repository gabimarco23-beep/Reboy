//! Une partie en cours : moteur, rythme, son, sauvegardes. Tout se passe sur le fil de la fenêtre,
//! pendant le dessin, car certains moteurs utilisent la carte graphique.

use crate::audio::Audio;
use crate::bench;
use crate::libretro::{self, rule, Core, LoadRequest, Rule};
use crate::library::Game;
use crate::n3ds;
use crate::pad::{Hub, Shot, View};
use crate::platform::Platform;
use crate::readahead::ReadAhead;
use crate::rpgm;
use crate::saves::{self, SavePaths};
use crate::settings::{ConsoleSettings, Settings, WiiUScreen};
use crate::shaders;
use crate::stretch::Stretch;
use crate::video::{self, Part, Renderer};
use eframe::glow;
use flate2::{read::ZlibDecoder, write::ZlibEncoder, Compression};
use std::collections::VecDeque;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

pub const SLOTS: usize = 10;
/// Taille maximale d'une sauvegarde rapide de RPG Maker, en Mio. Pokémon Z en demande déjà 175 au début du jeu.
const STATE_MIB: usize = 512;
/// Version d'OpenGL dont Cemu a besoin.
const CEMU_GL: (u32, u32) = (4, 5);

pub enum Command {
    SaveState(usize),
    LoadState(usize),
    Reset,
    Screenshot(PathBuf),
}

pub struct Session {
    pub game: Game,
    pub paths: SavePaths,
    pub engine: String,
    pub paused: bool,
    pub fast_forward: u32,
    stretch: Stretch,
    pub commands: Vec<Command>,
    /// Messages à montrer au joueur.
    pub notices: Vec<String>,
    /// Le moteur ne peut pas continuer : la partie doit être fermée.
    pub fatal: bool,
    pub frames: u64,
    /// 3DS : nom du joueur pas encore écrit dans les réglages de la console.
    name_later: Option<(PathBuf, String)>,
    core: Core,
    audio: Audio,
    /// Contenu de la cartouche tel qu'il est sur le disque.
    saved_ram: Vec<u8>,
    ram_checked: Instant,
    clock: Clock,
    /// Voir show_screen.
    screen: Option<WiiUScreen>,
    /// Les jeux 3DS lisent leur fichier pendant la partie ; les autres sont chargés en entier au début.
    _ahead: Option<ReadAhead>,
    background_shaders: bool,
    shader_cache: PathBuf,
}

/// Combien d'images calculer à chaque rafraîchissement de l'écran.
struct Clock {
    last: Option<Instant>,
    /// Durées des derniers rafraîchissements, en secondes.
    recent: VecDeque<f64>,
    owed: f64,
}

impl Clock {
    fn new() -> Clock {
        Clock { last: None, recent: VecDeque::new(), owed: 0.0 }
    }

    /// Durée d'un rafraîchissement de l'écran. Une saccade n'y compte pas : le rythme ne s'en trouve pas changé ensuite.
    fn period(&self) -> f64 {
        let mut t: Vec<f64> = self.recent.iter().copied().collect();
        t.sort_by(f64::total_cmp);
        let middle = t[t.len() / 2];
        let usual = t.iter().filter(|d| (*d / middle - 1.0).abs() < 0.4);
        usual.clone().sum::<f64>() / usual.count() as f64
    }

    fn steps(&mut self, now: Instant, fps: f64) -> u32 {
        let Some(last) = self.last.replace(now) else { return 1 };
        let dt = now.duration_since(last).as_secs_f64();
        if dt > 0.25 || dt <= 0.0 {
            // Fenêtre déplacée, ordinateur occupé… : on repart sans rattraper le retard
            self.owed = 0.0;
            return 1;
        }
        self.recent.push_back(dt);
        if self.recent.len() > 90 {
            self.recent.pop_front();
        }
        let period = self.period();
        let ratio = period * fps;
        // Écran à la même cadence que la console (60 Hz pour 59,7) : une image chacun, sans saccade.
        // Le son absorbe la petite différence.
        if (ratio - 1.0).abs() < 0.01 {
            self.owed = 0.0;
            return 1;
        }
        // Écran à 120, 180 ou 240 Hz : une image tous les 2, 3 ou 4 rafraîchissements, toujours au même rang
        let every = (1.0 / ratio).round();
        let ratio = if every > 1.0 && (ratio * every - 1.0).abs() < 0.01 { 1.0 / every } else { ratio };
        // En rafraîchissements entiers : la fenêtre se réveille un peu tôt ou un peu tard, pas l'écran
        let turns = dt / period;
        let whole = turns.round();
        self.owed += if whole >= 1.0 && (turns - whole).abs() < 0.3 { whole } else { turns } * ratio;
        let n = (self.owed + 1e-6).floor();
        self.owed = (self.owed - n).max(0.0);
        (n as u32).min(4)
    }
}

/// Où chercher les moteurs : à côté du programme, puis ceux installés par le système (Linux).
pub fn core_dirs() -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    if let Some(d) = std::env::var_os("REBOY_CORES") {
        dirs.push(d.into());
    }
    if let Some(d) = std::env::current_exe().ok().and_then(|e| Some(e.parent()?.join("cores"))) {
        dirs.push(d);
    }
    if cfg!(target_os = "linux") {
        dirs.push("/usr/lib/x86_64-linux-gnu/libretro".into());
        dirs.push("/usr/lib/libretro".into());
    }
    dirs
}

pub fn find_core(p: Platform) -> Option<PathBuf> {
    let ext = std::env::consts::DLL_EXTENSION;
    p.cores().iter().find_map(|name| {
        core_dirs().iter().map(|d| d.join(format!("{name}_libretro.{ext}"))).find(|f| f.is_file())
    })
}

/// Azahar demande OpenGL 4.3 ; sans lui, tout est calculé par le processeur.
fn n3ds_on_gpu() -> bool {
    libretro::has_gl((4, 3))
}

/// Multiples de 320 × 240 que connaît le moteur de la N64, parmi ceux proposés au joueur.
pub const N64_SIZES: [u32; 5] = [1, 2, 3, 4, 6];

/// Réglages de ReBoy traduits en options des moteurs.
/// `screen` : ce que montre l'image sur Wii U ; le réglage du joueur si `None`.
fn core_options(p: Platform, settings: &Settings, screen: Option<WiiUScreen>) -> Vec<Rule> {
    let s = settings.console(p);
    match p {
        Platform::Gba | Platform::Gbc => {
            let color: &[&str] = if s.color_correction { &["auto", "emulate hardware", "accurate", "gbc only", "enabled", "on"] } else { &["off", "disabled"] };
            let blend: &[&str] = if s.frame_blending { &["mix_smart", "mix", "accurate", "enabled", "on"] } else { &["off", "disabled"] };
            vec![
                rule("_use_bios", &["off"]),
                rule("sgb_borders", &["off", "disabled"]),
                rule("color_correction", color),
                rule("color_correction_mode", color),
                rule("interframe_blending", blend),
                rule("mix_frames", blend),
            ]
        }
        Platform::Nds => {
            let n = s.resolution.clamp(1, 8);
            let (w, h) = (256 * n, 192 * n);
            let gl = n > 1;
            vec![
                rule("render_mode", &[if gl { "opengl" } else { "software" }]),
                rule("opengl_renderer", if gl { &["enabled"] } else { &["disabled"] }),
                Rule { key: "opengl_resolution".into(), values: vec![n.to_string(), format!("{n}x native ({w}x{h})")] },
                Rule { key: "internal_resolution".into(), values: vec![format!("{w}x{h}")] },
                rule("screen_layout1", &["top-bottom", "top/bottom"]),
                rule("screen_layout", &["top/bottom", "top-bottom"]),
                rule("screens_layout", &["top/bottom"]),
                rule("number_of_screen_layouts", &["1"]),
                rule("screen_gap", &["0"]),
                rule("screens_gap", &["0"]),
                rule("console_mode", &["ds"]),
                rule("touch_mode", &["pointer", "touch", "auto"]),
                rule("pointer_type", &["touch"]),
                rule("boot_mode", &["direct"]),
                rule("boot_directly", &["enabled"]),
                rule("sysfile_mode", &["builtin", "built-in", "built_in"]),
                rule("use_external_bios", &["disabled"]),
                rule("jit_enable", &["enabled"]),
            ]
        }
        Platform::WiiU => {
            vec![
                // ReBoy dessine en OpenGL
                rule("cemu_gpu_api", &["OpenGL"]),
                rule("cemu_console_language", &["French"]),
                rule("cemu_internal_resolution", &[["native", "2x", "3x"][s.resolution.clamp(1, 3) as usize - 1]]),
                // ReBoy change d'écran lui-même (voir App::wii_u_screen)
                rule("cemu_number_of_screen_layouts", &["1"]),
                rule("cemu_screen_layout1", &[screen.unwrap_or(s.wiiu_screen).option()]),
                rule("cemu_drc_position", &[if s.swap_screens && screen.is_none() { "swapped" } else { "normal" }]),
            ]
        }
        Platform::N3ds => {
            let o = &settings.n3ds;
            let flag = |on: bool| [if on { "enabled" } else { "disabled" }];
            let gl = n3ds_on_gpu();
            let near = |n: u32, step: u32| (n / step * step).to_string();
            vec![
                rule("graphics_api", &[if gl { "OpenGL" } else { "Software" }]),
                rule("resolution_factor", &[&if gl { s.resolution.clamp(1, 8) } else { 1 }.to_string()]),
                // L'image a toujours les deux écrans l'un au-dessus de l'autre : ReBoy les place lui-même
                rule("frontend_layout", &["off"]),
                rule("layout_option", &["default"]),
                rule("citra_swap_screen", &["Top"]),
                rule("use_libretro_save_path", &["LibRetro Default"]),
                rule("use_virtual_sd", &["enabled"]),
                rule("use_cpu_jit", &["enabled"]),
                rule("use_hw_shader", &["enabled"]),
                rule("use_shader_jit", &["enabled"]),
                rule("use_disk_shader_cache", &["enabled"]),
                rule("audio_emulation", &["hle"]),
                // Le stylet est à la souris : le stick droit ne le déplace pas
                rule("analog_function", &["c_stick"]),
                rule("enable_mouse_touchscreen", &["enabled"]),
                rule("enable_touch_touchscreen", &["enabled"]),
                rule("shaders_accurate_mul", &flag(o.accurate_mul)),
                rule("texture_filter", &[o.texture_filter.core_value()]),
                rule("custom_textures", &flag(o.custom_textures)),
                rule("render_3d", &[if o.anaglyph { "anaglyph" } else { "off" }]),
                rule("factor_3d", &[&near(o.depth.min(100), 10)]),
                rule("language_value", &[&o.language]),
                rule("region_value", &[&o.region]),
                rule("is_new_3ds", &[if o.new_3ds { "New 3DS" } else { "Old 3DS" }]),
                rule("cpu_clock_percentage", &[&near(o.cpu_clock.clamp(25, 400), 25)]),
            ]
        }
        Platform::N64 => {
            let n = N64_SIZES.iter().rev().find(|n| **n <= s.resolution).unwrap_or(&1);
            vec![
                rule("mupen64plus-rdp-plugin", &["gliden64"]),
                rule("mupen64plus-43screensize", &[&format!("{}x{}", 320 * n, 240 * n)]),
                rule("mupen64plus-aspect", &["4:3"]),
                rule("mupen64plus-cpucore", &["dynamic_recompiler"]),
                // Les boutons C ont chacun leur numéro : voir n64_core dans input.rs
                rule("mupen64plus-alt-map", &["True"]),
                // Avec son propre fil, le moteur dessinerait hors du contexte OpenGL de ReBoy
                rule("mupen64plus-ThreadedRenderer", &["False"]),
                rule("mupen64plus-pak1", &["memory"]),
            ]
        }
        Platform::Rpgm => {
            let scripts = rpgm::script_options().map(|key| Rule { key: key.into(), values: vec!["enabled".into()] });
            scripts.chain([rule("mkxp-z_threadedAudio", &["disabled"]), rule("mkxp-z_saveStateSize", &[&STATE_MIB.to_string()])]).collect()
        }
    }
}

/// Une sauvegarde rapide de RPG Maker contient toute la mémoire du jeu, surtout du vide.
fn pack(data: &[u8]) -> Vec<u8> {
    let used = data.iter().rposition(|b| *b != 0).map_or(0, |i| i + 1); // le reste, vide, est rendu par `unpack`
    let mut z = ZlibEncoder::new(Vec::new(), Compression::fast());
    z.write_all(&data[..used]).and_then(|_| z.finish()).unwrap_or_default() // en mémoire : ne peut pas échouer
}

fn unpack(data: Vec<u8>, size: usize) -> Vec<u8> {
    let mut out = vec![];
    // Abîmée : le moteur la refusera
    let _ = ZlibDecoder::new(&data[..]).read_to_end(&mut out);
    out.resize(size, 0);
    out
}

impl Session {
    pub fn start(root: &Path, game: &Game, settings: &Settings) -> Result<Session, String> {
        let core_path = find_core(game.platform)
            .ok_or_else(|| format!("Le moteur {} est introuvable. Réinstalle ReBoy avec son dossier « cores ».", game.platform.name()))?;
        if game.platform == Platform::WiiU && !libretro::has_gl(CEMU_GL) {
            let (major, minor) = libretro::gl_version();
            return Err(format!("La Wii U demande une carte graphique avec OpenGL 4.5, et celle-ci s'arrête à {major}.{minor}. Si elle est récente, mets son pilote à jour."));
        }
        let paths = SavePaths::new(root, game, &settings.profile);
        // Une sauvegarde présente mais illisible ne doit surtout pas être remplacée par une vide.
        let sav = paths.sav();
        let disk = if sav.exists() { Some(std::fs::read(&sav).map_err(|e| format!("Sauvegarde illisible : {e}"))?) } else { None };
        paths.backup();

        // DeSmuME (secours sous Linux) range ses propres fichiers et plante en voulant importer notre .sav
        let desmume = core_path.file_name().is_some_and(|n| n.to_string_lossy().starts_with("desmume"));
        let n3ds = game.platform == Platform::N3ds;
        let core_saves = match () {
            _ if desmume => paths.save_dir.join("desmume"),
            _ if matches!(game.platform, Platform::Rpgm | Platform::WiiU) => paths.game_dir(),
            _ => paths.save_dir.clone(),
        };
        let system_dir = root.join("system").join(game.platform.id());
        let notices = match game.platform {
            Platform::Rpgm => rpgm::prepare(&system_dir, &game.path),
            Platform::N3ds if !n3ds_on_gpu() => vec!["Cette carte graphique n'a pas OpenGL 4.3 : le jeu 3DS sera très lent. Mets son pilote à jour.".into()],
            _ => vec![],
        };
        let name = settings.n3ds_name();
        let name_later = (n3ds && !n3ds::set_username(root, &name)).then(|| (root.to_path_buf(), name));
        let mut core = Core::load(&LoadRequest {
            core: &core_path,
            rom: &game.path,
            name: &paths.base,
            system_dir: &system_dir,
            save_dir: &core_saves,
            cache_dir: &root.join("cache"),
            options: &core_options(game.platform, settings, None),
            in_place: game.platform.in_place(),
            cemu: game.platform == Platform::WiiU,
        })
        .map_err(|e| if n3ds { n3ds::explain(e) } else { e })?;
        let mut saved_ram = Vec::new();
        if let Some(ram) = core.save_ram() {
            if let Some(d) = disk {
                let n = d.len().min(ram.len());
                ram[..n].copy_from_slice(&d[..n]);
            }
            saved_ram = ram.to_vec();
        }
        let mut audio = Audio::open();
        audio.volume = settings.gain();
        Ok(Session {
            game: game.clone(),
            paths,
            engine: core.name.clone(),
            paused: false,
            fast_forward: 1,
            stretch: Stretch::default(),
            commands: vec![],
            notices,
            fatal: false,
            frames: 0,
            name_later,
            core,
            audio,
            saved_ram,
            ram_checked: Instant::now(),
            clock: Clock::new(),
            background_shaders: settings.n3ds.background_shaders,
            shader_cache: root.join("cache").join("shaders-3ds"),
            _ahead: n3ds.then(|| ReadAhead::start(&game.path)),
            screen: None,
        })
    }

    pub fn apply(&mut self, settings: &Settings) {
        self.audio.volume = settings.gain();
        libretro::apply_options(&core_options(self.game.platform, settings, self.screen));
    }

    /// Wii U : écran à montrer à la place de celui des réglages.
    pub fn show_screen(&mut self, screen: Option<WiiUScreen>, settings: &Settings) {
        if self.screen != screen {
            self.screen = screen;
            self.apply(settings);
        }
    }

    /// Le téléphone montre l'écran du GamePad, la fenêtre celui de la télé.
    pub fn split(&self) -> bool {
        self.screen == Some(WiiUScreen::Vertical)
    }

    /// Avance le jeu et dessine. Le contexte OpenGL de la fenêtre doit être actif.
    pub fn frame(&mut self, gl: &glow::Context, r: &mut Renderer, parts: &[Part], console: &ConsoleSettings, screen: [u32; 2], phone: Option<&Hub>) {
        use glow::HasContext;
        let window = unsafe { gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING) };
        let on_phone = phone.filter(|h| h.full());
        self.advance(gl, r, on_phone, console);
        unsafe { gl.bind_framebuffer(glow::FRAMEBUFFER, window) };
        let mut f = libretro::frame();
        r.upload(gl, &mut f);
        if let Some((hub, scale)) = phone.and_then(|h| Some((h, h.screen_scale()?))) {
            let p = self.game.platform;
            // Menu ouvert : c'est la fenêtre entière qui part (voir App::show_window)
            let view = match on_phone {
                Some(_) if self.paused => None,
                Some(_) => Some(View::Game),
                None => (p.dual_screen() || self.split()).then_some(View::Bottom),
            };
            if view == Some(View::Bottom) && self.split() {
                if let Some((width, height, pixels)) = r.read_game_pad(gl, &f, video::TV_PART, video::GAME_PAD) {
                    hub.show(Shot { view: View::Bottom, width, height, pixels });
                }
                r.draw(gl, &f, parts, console.filter, screen);
                return;
            }
            if let Some((view, (width, height, pixels))) = view.and_then(|v| Some((v, r.read_for_phone(gl, &f, p, v == View::Game, scale)?))) {
                hub.show(Shot { view, width, height, pixels });
            }
        }
        r.draw(gl, &f, parts, console.filter, screen);
    }

    fn advance(&mut self, gl: &glow::Context, r: &mut Renderer, phone: Option<&Hub>, console: &ConsoleSettings) {
        let n3ds = self.game.platform == Platform::N3ds;
        if let Some(hw) = self.core.hw() {
            // Avant chaque image : le moteur peut avoir demandé une image plus grande.
            let g = self.core.av().geometry;
            let size = if n3ds {
                // Azahar annonce au plus 8000 × 4800, soit 150 Mo : la définition choisie suffit
                let (n, (w, h)) = (console.resolution.clamp(1, 8), Platform::N3ds.frame_size());
                (g.base_width.max(w * n), g.base_height.max(h * n))
            } else {
                (g.max_width.max(g.base_width), g.max_height.max(g.base_height))
            };
            match r.prepare_target(gl, &hw, size) {
                Ok(fbo) => libretro::set_framebuffer(fbo),
                Err(e) => {
                    self.notices.push(format!("La carte graphique refuse ce réglage : {e}. Mets la définition 3D sur 1×."));
                    self.fatal = true;
                    return;
                }
            }
            if !self.core.ready() {
                if let Some(loader) = libretro::gl_loader() {
                    let wanted = n3ds && n3ds_on_gpu() && self.background_shaders;
                    shaders::begin(gl, &loader, &self.shader_cache, wanted);
                }
                self.core.context_reset();
                video::restore_gl(gl);
                // Azahar n'ouvre le jeu qu'ici : un message veut dire qu'il n'a pas pu
                let why = if n3ds { libretro::take_messages() } else { vec![] };
                if !why.is_empty() {
                    self.notices.extend(why.into_iter().map(n3ds::explain));
                    self.fatal = true;
                    return;
                }
            }
            video::before_core(gl);
        }
        let speed = if self.game.platform == Platform::WiiU { 1.0 } else { console.speed.clamp(50, 200) as f64 / 100.0 };
        let steps = if self.paused {
            self.clock.last = None;
            0
        } else {
            let due = self.clock.steps(Instant::now(), self.core.av().timing.fps * speed);
            // Cemu attend lui-même chaque image : rattraper un retard ne ferait que l'aggraver
            let due = if self.game.platform == Platform::WiiU { due.min(1) } else { due };
            due * self.fast_forward.max(1)
        };
        // Tout premier jeu 3DS : la console vient de créer ses réglages. On y met le nom, et le jeu recommence
        if let Some((root, name)) = self.name_later.take_if(|_| self.frames > 0) {
            if n3ds::set_username(&root, &name) {
                self.core.reset();
            }
        }
        // Azahar dessine aussi pendant une sauvegarde rapide : il lui faut l'état OpenGL qu'il a laissé à l'image d'avant
        let steps = if n3ds && !self.commands.is_empty() { steps.max(1) } else { steps };
        let started = Instant::now();
        shaders::frame();
        for i in 0..steps {
            libretro::skip_video(i + 1 < steps);
            self.core.run();
            self.frames += 1;
            let sound = self.core.take_audio();
            if self.fast_forward <= 1 {
                let rate = self.core.av().timing.sample_rate;
                let sound = if speed == 1.0 { sound } else { self.stretch.run(&sound, rate, speed) };
                match phone {
                    Some(hub) => hub.play(&sound, rate),
                    None => self.audio.push(&sound, rate),
                }
            }
        }
        libretro::skip_video(false);
        bench::record(started.elapsed(), self.frames, steps);
        let messages = libretro::take_messages();
        self.notices.extend(messages.into_iter().map(|m| if n3ds { n3ds::explain(m) } else { m }));
        for c in std::mem::take(&mut self.commands) {
            self.execute(c, gl, r);
        }
        video::restore_gl(gl);
        if self.ram_checked.elapsed() > Duration::from_secs(1) {
            self.flush();
        }
    }

    fn execute(&mut self, c: Command, gl: &glow::Context, r: &mut Renderer) {
        let msg = match c {
            Command::SaveState(slot) => {
                let result = self.core.save_state().ok_or("le moteur a refusé".to_string()).and_then(|d| {
                    let d = if self.game.platform == Platform::Rpgm { pack(&d) } else { d };
                    saves::write_atomic(&self.paths.state(slot), &d).map_err(|e| e.to_string())
                });
                match result {
                    Ok(()) => {
                        if let Some((w, h, px)) = r.read(gl, &libretro::frame()) {
                            let _ = saves::write_png(&self.paths.thumb(slot), w, h, &px);
                        }
                        format!("Sauvegarde rapide {} enregistrée", slot + 1)
                    }
                    Err(e) => format!("Sauvegarde rapide impossible : {e}"),
                }
            }
            Command::LoadState(slot) => match std::fs::read(self.paths.state(slot)).map(|d| if self.game.platform == Platform::Rpgm { unpack(d, STATE_MIB << 20) } else { d }) {
                Ok(d) if self.core.load_state(&d) => {
                    self.audio.clear();
                    format!("Sauvegarde rapide {} chargée", slot + 1)
                }
                Ok(_) => "Cette sauvegarde rapide vient d'un autre moteur ou d'une autre version".into(),
                Err(_) => format!("L'emplacement {} est vide", slot + 1),
            },
            Command::Reset => {
                self.core.reset();
                self.audio.clear();
                return;
            }
            Command::Screenshot(path) => match r.read(gl, &libretro::frame()) {
                Some((w, h, px)) => match saves::write_png(&path, w, h, &px) {
                    Ok(()) => format!("Capture enregistrée : {}", path.display()),
                    Err(e) => format!("Capture impossible : {e}"),
                },
                None => "Rien à capturer pour l'instant".into(),
            },
        };
        self.notices.push(msg);
    }

    /// Écrit la sauvegarde de la cartouche si le jeu l'a changée.
    pub fn flush(&mut self) {
        self.ram_checked = Instant::now();
        let Some(ram) = self.core.save_ram() else { return };
        if ram == self.saved_ram.as_slice() {
            return;
        }
        match saves::write_atomic(&self.paths.sav(), ram) {
            Ok(()) => self.saved_ram = ram.to_vec(),
            Err(e) => self.notices.push(format!("La sauvegarde n'a pas pu être écrite : {e}")),
        }
    }

    /// Ferme la partie ; à appeler avec le contexte OpenGL actif. Renvoie les derniers messages.
    pub fn close(mut self, gl: &glow::Context, r: &mut Renderer) -> Vec<String> {
        use glow::HasContext;
        let window = unsafe { gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING) };
        self.flush();
        let notices = std::mem::take(&mut self.notices);
        drop(self);
        shaders::end();
        r.drop_target(gl);
        unsafe { gl.bind_framebuffer(glow::FRAMEBUFFER, window) };
        video::restore_gl(gl);
        *libretro::frame() = Default::default();
        notices
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(hz: f64, fps: f64, seconds: f64) -> u32 {
        let mut c = Clock::new();
        let t0 = Instant::now();
        (0..(hz * seconds) as u32).map(|i| c.steps(t0 + Duration::from_secs_f64(i as f64 / hz), fps)).sum()
    }

    #[test]
    fn matches_60_hz_screen_exactly() {
        assert_eq!(run(60.0, 59.7275, 10.0), 600);
    }

    #[test]
    fn keeps_console_speed_on_fast_screens() {
        for hz in [75.0, 120.0, 144.0, 240.0, 30.0] {
            let n = run(hz, 59.7275, 10.0);
            assert!((594..=601).contains(&n), "{hz} Hz : {n}");
        }
    }

    /// Images calculées à chaque rafraîchissement, avec une fenêtre qui se réveille à ± 3 ms et un arrêt de 180 ms.
    fn after_a_hitch(hz: f64) -> Vec<u32> {
        let (mut c, t0) = (Clock::new(), Instant::now());
        let steps = |i: u32| {
            let late = if i > 300 { 0.18 } else { 0.0 };
            let wobble = [0.0, 0.003, 0.001, 0.0025, 0.0005][i as usize % 5] * 60.0 / hz;
            c.steps(t0 + Duration::from_secs_f64(i as f64 / hz + late + wobble), 59.7275)
        };
        (0..600).map(steps).skip(302).collect()
    }

    #[test]
    fn stays_even_after_a_hitch() {
        assert!(after_a_hitch(60.0).iter().all(|n| *n == 1));
        assert!(after_a_hitch(120.0).windows(2).skip(4).all(|w| w[0] + w[1] == 1));
    }
}
