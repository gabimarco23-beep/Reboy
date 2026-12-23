//! Une partie en cours : moteur, rythme, son, sauvegardes. Tout se passe sur le fil de la fenêtre,
//! pendant le dessin, car certains moteurs utilisent la carte graphique.

use crate::audio::Audio;
use crate::libretro::{self, rule, Core, LoadRequest, Rule};
use crate::library::Game;
use crate::pad::{Hub, Shot, View};
use crate::platform::Platform;
use crate::rpgm;
use crate::saves::{self, SavePaths};
use crate::settings::{ConsoleSettings, Settings};
use crate::video::{self, Part, Renderer};
use eframe::glow;
use flate2::{read::ZlibDecoder, write::ZlibEncoder, Compression};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

pub const SLOTS: usize = 10;
/// Taille maximale d'une sauvegarde rapide de RPG Maker, en Mio. Pokémon Z en demande déjà 175 au début du jeu.
const STATE_MIB: usize = 1024;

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
    pub commands: Vec<Command>,
    /// Messages à montrer au joueur.
    pub notices: Vec<String>,
    /// Le moteur ne peut pas continuer : la partie doit être fermée.
    pub fatal: bool,
    pub frames: u64,
    core: Core,
    audio: Audio,
    /// Contenu de la cartouche tel qu'il est sur le disque.
    saved_ram: Vec<u8>,
    ram_checked: Instant,
    clock: Clock,
}

/// Combien d'images calculer à chaque rafraîchissement de l'écran.
struct Clock {
    last: Option<Instant>,
    /// Durée moyenne entre deux rafraîchissements.
    period: f64,
    owed: f64,
}

impl Clock {
    fn new() -> Clock {
        Clock { last: None, period: 0.0, owed: 0.0 }
    }

    fn steps(&mut self, now: Instant, fps: f64) -> u32 {
        let Some(last) = self.last.replace(now) else { return 1 };
        let dt = now.duration_since(last).as_secs_f64();
        if dt > 0.25 {
            // Fenêtre déplacée, ordinateur occupé… : on repart sans rattraper le retard
            self.owed = 0.0;
            return 1;
        }
        self.period = if self.period == 0.0 { dt } else { self.period * 0.95 + dt * 0.05 };
        let ratio = self.period * fps;
        // Écran à la même cadence que la console (60 Hz pour 59,7) : une image chacun, sans saccade.
        // Le son absorbe la petite différence.
        if (ratio - 1.0).abs() < 0.008 {
            self.owed = 0.0;
            return 1;
        }
        self.owed += dt * fps;
        let n = self.owed.floor();
        self.owed -= n;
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

/// Réglages de ReBoy traduits en options des moteurs.
fn core_options(p: Platform, s: &ConsoleSettings) -> Vec<Rule> {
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
        let paths = SavePaths::new(root, game, &settings.profile);
        // Une sauvegarde présente mais illisible ne doit surtout pas être remplacée par une vide.
        let sav = paths.sav();
        let disk = if sav.exists() { Some(std::fs::read(&sav).map_err(|e| format!("Sauvegarde illisible : {e}"))?) } else { None };
        paths.backup();

        // DeSmuME (secours sous Linux) range ses propres fichiers et plante en voulant importer notre .sav
        let desmume = core_path.file_name().is_some_and(|n| n.to_string_lossy().starts_with("desmume"));
        let folder = game.platform == Platform::Rpgm;
        let core_saves = match () {
            _ if desmume => paths.save_dir.join("desmume"),
            _ if folder => paths.game_dir(),
            _ => paths.save_dir.clone(),
        };
        let system_dir = root.join("system").join(game.platform.id());
        let notices = if folder { rpgm::prepare(&system_dir, &game.path) } else { vec![] };
        let mut core = Core::load(&LoadRequest {
            core: &core_path,
            rom: &game.path,
            name: &paths.base,
            system_dir: &system_dir,
            save_dir: &core_saves,
            cache_dir: &root.join("cache"),
            options: &core_options(game.platform, settings.console(game.platform)),
            folder,
        })?;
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
            commands: vec![],
            notices,
            fatal: false,
            frames: 0,
            core,
            audio,
            saved_ram,
            ram_checked: Instant::now(),
            clock: Clock::new(),
        })
    }

    pub fn apply(&mut self, settings: &Settings) {
        self.audio.volume = settings.gain();
        libretro::apply_options(&core_options(self.game.platform, settings.console(self.game.platform)));
    }

    /// Avance le jeu et dessine. Le contexte OpenGL de la fenêtre doit être actif.
    pub fn frame(&mut self, gl: &glow::Context, r: &mut Renderer, parts: &[Part], console: &ConsoleSettings, screen: [u32; 2], phone: Option<&Hub>) {
        use glow::HasContext;
        let window = unsafe { gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING) };
        let on_phone = phone.filter(|h| h.full());
        self.advance(gl, r, on_phone);
        unsafe { gl.bind_framebuffer(glow::FRAMEBUFFER, window) };
        let mut f = libretro::frame();
        r.upload(gl, &mut f);
        if let Some((hub, scale)) = phone.and_then(|h| Some((h, h.screen_scale()?))) {
            let nds = self.game.platform == Platform::Nds;
            // Menu ouvert : c'est la fenêtre entière qui part (voir App::show_window)
            let view = match on_phone {
                Some(_) if self.paused => None,
                Some(_) => Some(View::Game),
                None => nds.then_some(View::Bottom),
            };
            if let Some((view, (width, height, pixels))) = view.and_then(|v| Some((v, r.read_for_phone(gl, &f, nds, v == View::Game, scale)?))) {
                hub.show(Shot { view, width, height, pixels });
            }
        }
        r.draw(gl, &f, parts, console.filter, screen);
    }

    fn advance(&mut self, gl: &glow::Context, r: &mut Renderer, phone: Option<&Hub>) {
        if let Some(hw) = self.core.hw() {
            // Avant chaque image : le moteur peut avoir demandé une image plus grande.
            let g = self.core.av().geometry;
            match r.prepare_target(gl, &hw, (g.max_width.max(g.base_width), g.max_height.max(g.base_height))) {
                Ok(fbo) => libretro::set_framebuffer(fbo),
                Err(e) => {
                    self.notices.push(format!("La carte graphique refuse ce réglage : {e}. Mets la définition 3D sur 1×."));
                    self.fatal = true;
                    return;
                }
            }
            if !self.core.ready() {
                self.core.context_reset();
                video::restore_gl(gl);
            }
        }
        let steps = if self.paused {
            self.clock.last = None;
            0
        } else {
            self.clock.steps(Instant::now(), self.core.av().timing.fps) * self.fast_forward.max(1)
        };
        for i in 0..steps {
            libretro::skip_video(i + 1 < steps);
            self.core.run();
            self.frames += 1;
            let sound = self.core.take_audio();
            if self.fast_forward <= 1 {
                let rate = self.core.av().timing.sample_rate;
                match phone {
                    Some(hub) => hub.play(&sound, rate),
                    None => self.audio.push(&sound, rate),
                }
            }
        }
        libretro::skip_video(false);
        self.notices.extend(libretro::take_messages());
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
}
