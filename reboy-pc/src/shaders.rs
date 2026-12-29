//! Effets graphiques (shaders) de la 3DS préparés en arrière-plan.
//!
//! La première fois qu'une scène apparaît, Azahar fait préparer ses shaders par la carte graphique et l'attend :
//! 20 à 40 ms chacun sur une puce Intel, et parfois des dizaines d'un coup, soit plus d'une seconde d'arrêt.
//! ReBoy se place entre les deux. Azahar croit le shader prêt tout de suite ; un autre fil le prépare avec un
//! contexte OpenGL partagé. En attendant, ce qui devait être dessiné avec ne l'est pas, pendant quelques images.
//! Le résultat est gardé sur le disque : la fois suivante, il est prêt aussitôt.
//!
//! Seuls les shaders des jeux passent par ici. Ils fixent eux-mêmes leurs emplacements (`layout(binding = …)`) :
//! Azahar ne demande rien au programme entre sa création et le dessin.

use crate::gl_worker;
use crate::libretro::GlLoader;
use eframe::glow::{self, HasContext};
use std::collections::{HashMap, HashSet, VecDeque};
use std::ffi::{c_char, c_void, CStr};
use std::num::NonZeroU32;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering::Relaxed};
use std::sync::{Condvar, LazyLock, Mutex, MutexGuard};
use std::time::{Duration, Instant};

/// Attente permise par image avant de se passer d'un dessin : un shader presque prêt ne manque alors pas.
const PATIENCE: Duration = Duration::from_millis(4);
const WORKERS: usize = 2;

const VERTEX: u32 = 0x8B31;
const FRAGMENT: u32 = 0x8B30;
const GEOMETRY: u32 = 0x8DD9;
const COMPILE_STATUS: u32 = 0x8B81;
const LINK_STATUS: u32 = 0x8B82;

struct Shader {
    kind: u32,
    /// Texte d'un shader de jeu, pas encore donné à la carte graphique.
    source: Option<String>,
}

struct Job {
    program: u32,
    kind: u32,
    source: String,
    file: PathBuf,
}

#[derive(Default)]
struct State {
    shaders: HashMap<u32, Shader>,
    /// Shader de jeu attaché à chaque programme pas encore lié.
    attached: HashMap<u32, u32>,
    jobs: VecDeque<Job>,
    /// Programmes en préparation ; `true` = Azahar n'en veut plus, à effacer une fois fini.
    pending: HashMap<u32, bool>,
    /// Programmes que la carte graphique a refusés : jamais dessinés.
    broken: HashSet<u32>,
    /// Programme voulu pour chaque étape (sommets, géométrie, couleurs).
    stages: [u32; 3],
    cache: Option<PathBuf>,
    /// Shaders déjà sur le disque.
    known: HashSet<String>,
    patience: Duration,
    skipped: u32,
}

static STATE: LazyLock<Mutex<State>> = LazyLock::new(Default::default);
static DONE: Condvar = Condvar::new();
static WORK: Condvar = Condvar::new();
static ON: AtomicBool = AtomicBool::new(false);
static WORKING: AtomicUsize = AtomicUsize::new(0);
/// Une étape au moins a été retenue : chemin rapide, lu à chaque dessin.
static WAITING: AtomicBool = AtomicBool::new(false);
static CURRENT: AtomicU32 = AtomicU32::new(0);

fn state() -> MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

/// Pour un jeu qui commence. Le contexte OpenGL de la fenêtre doit être actif, et aucun moteur chargé.
pub fn begin(gl: &glow::Context, loader: &GlLoader, cache: &Path, wanted: bool) {
    let mut s = state();
    *s = State { patience: PATIENCE, ..Default::default() };
    WAITING.store(false, Relaxed);
    CURRENT.store(0, Relaxed);
    if wanted && WORKING.load(Relaxed) == 0 {
        for i in 0..WORKERS {
            // Sans contexte partagé, Azahar prépare ses shaders lui-même, comme avant
            let Some(context) = gl_worker::shared(loader) else { break };
            let loader = loader.clone();
            let run = move || if context.enter() { work(&loader) } else { WORKING.fetch_sub(1, Relaxed); ON.store(WORKING.load(Relaxed) > 0, Relaxed) };
            WORKING.fetch_add(1, Relaxed);
            if std::thread::Builder::new().name(format!("shaders {i}")).spawn(run).is_err() {
                WORKING.fetch_sub(1, Relaxed);
            }
        }
    }
    ON.store(wanted && WORKING.load(Relaxed) > 0, Relaxed);
    if ON.load(Relaxed) {
        // Un shader préparé ne vaut que pour cette carte et ce pilote
        let driver = unsafe { [glow::VENDOR, glow::RENDERER, glow::VERSION].map(|n| gl.get_parameter_string(n)) }.join("\n");
        let dir = cache.join(&hash(&[&driver])[..16]);
        if std::fs::create_dir_all(&dir).is_ok() {
            s.known = std::fs::read_dir(&dir).into_iter().flatten().flatten().filter_map(|e| e.file_name().into_string().ok()).collect();
            s.cache = Some(dir);
        }
    }
}

/// Fin de la partie : ce qui attendait n'est plus utile.
pub fn end() {
    state().jobs.clear();
}

/// Une nouvelle image commence.
pub fn frame() {
    if ON.load(Relaxed) {
        state().patience = PATIENCE;
    }
}

/// Dessins sautés depuis le dernier appel, et shaders encore en préparation.
pub fn report() -> (u32, usize) {
    let mut s = state();
    (std::mem::take(&mut s.skipped), s.pending.len())
}

fn hash(parts: &[&str]) -> String {
    let mut h = ring::digest::Context::new(&ring::digest::SHA256);
    parts.iter().for_each(|p| h.update(p.as_bytes()));
    h.finish().as_ref().iter().map(|b| format!("{b:02x}")).collect()
}

/// Shader écrit pour un jeu, et non pour les besoins d'Azahar.
fn from_game(source: &str) -> bool {
    source.contains("uniform vs_data {") || source.contains("uniform fs_data {")
}

// ---- Autre fil ----

fn work(loader: &GlLoader) {
    let gl = unsafe { glow::Context::from_loader_function_cstr(|n| loader(n)) };
    loop {
        let job = {
            let mut s = state();
            loop {
                match s.jobs.pop_front() {
                    Some(j) => break j,
                    None => s = WORK.wait(s).unwrap_or_else(|e| e.into_inner()),
                }
            }
        };
        let program = glow::NativeProgram(NonZeroU32::new(job.program).unwrap());
        let ok = unsafe { build(&gl, program, &job) };
        let gone = {
            let mut s = state();
            if !ok {
                s.broken.insert(job.program);
            }
            s.pending.remove(&job.program) == Some(true)
        };
        DONE.notify_all();
        if gone {
            unsafe { gl.delete_program(program) };
            state().broken.remove(&job.program);
        } else if ok {
            unsafe { save(&gl, program, &job.file) };
        }
    }
}

unsafe fn build(gl: &glow::Context, program: glow::NativeProgram, job: &Job) -> bool {
    std::thread::sleep(crate::bench::shader_delay());
    let Ok(shader) = gl.create_shader(job.kind) else { return false };
    gl.shader_source(shader, &job.source);
    gl.compile_shader(shader);
    gl.attach_shader(program, shader);
    gl.link_program(program);
    let ok = gl.get_program_link_status(program);
    if !ok {
        eprintln!("Shader refusé : {} {}", gl.get_shader_info_log(shader), gl.get_program_info_log(program));
    }
    gl.detach_shader(program, shader);
    gl.delete_shader(shader);
    // L'autre contexte ne voit le programme complet qu'une fois ces ordres finis
    gl.finish();
    ok
}

unsafe fn save(gl: &glow::Context, program: glow::NativeProgram, file: &Path) {
    let Some(b) = gl.get_program_binary(program).filter(|b| !b.buffer.is_empty()) else { return };
    let mut data = b.format.to_le_bytes().to_vec();
    data.extend(&b.buffer);
    let _ = crate::saves::write_atomic(file, &data);
}

// ---- Fonctions OpenGL vues par Azahar ----

macro_rules! hooks {
    ($($name:literal $slot:ident $ours:ident ($($arg:ident: $t:ty),*) $(-> $r:ty)? $body:block)*) => {
        $(
            static $slot: AtomicUsize = AtomicUsize::new(0);
            #[allow(clippy::too_many_arguments)]
            unsafe extern "system" fn $ours($($arg: $t),*) $(-> $r)? $body
        )*
        /// La fonction à donner à Azahar à la place de `p`.
        pub fn hook(name: &CStr, p: *const c_void) -> *const c_void {
            if !ON.load(Relaxed) || p.is_null() {
                return p;
            }
            match name.to_bytes() {
                $($name => { $slot.store(p as usize, Relaxed); $ours as unsafe extern "system" fn($($t),*) $(-> $r)? as *const c_void })*
                _ => p,
            }
        }
    };
}

/// Appelle la vraie fonction.
macro_rules! real {
    ($slot:ident ($($t:ty),*) $(-> $r:ty)? ; $($arg:expr),*) => {
        std::mem::transmute::<usize, unsafe extern "system" fn($($t),*) $(-> $r)?>($slot.load(Relaxed))($($arg),*)
    };
}

hooks! {
    b"glCreateShader" CREATE_SHADER create_shader(kind: u32) -> u32 {
        let id = real!(CREATE_SHADER(u32) -> u32; kind);
        state().shaders.insert(id, Shader { kind, source: None });
        id
    }
    b"glShaderSource" SHADER_SOURCE shader_source(id: u32, count: i32, text: *const *const c_char, len: *const i32) {
        let source = (0..count as usize).fold(String::new(), |all, i| {
            let part = *text.add(i);
            let n = if len.is_null() { -1 } else { *len.add(i) };
            let bytes = if n < 0 { CStr::from_ptr(part).to_bytes() } else { std::slice::from_raw_parts(part.cast(), n as usize) };
            all + &String::from_utf8_lossy(bytes)
        });
        if from_game(&source) {
            if let Some(s) = state().shaders.get_mut(&id).filter(|s| matches!(s.kind, VERTEX | GEOMETRY | FRAGMENT)) {
                s.source = Some(source);
                return;
            }
        }
        real!(SHADER_SOURCE(u32, i32, *const *const c_char, *const i32); id, count, text, len)
    }
    b"glCompileShader" COMPILE compile_shader(id: u32) {
        if !ours(id) {
            real!(COMPILE(u32); id)
        }
    }
    b"glGetShaderiv" SHADER_IV get_shader(id: u32, what: u32, out: *mut i32) {
        if ours(id) {
            *out = (what == COMPILE_STATUS) as i32;
        } else {
            real!(SHADER_IV(u32, u32, *mut i32); id, what, out)
        }
    }
    b"glAttachShader" ATTACH attach(program: u32, id: u32) {
        if ours(id) {
            state().attached.insert(program, id);
        } else {
            real!(ATTACH(u32, u32); program, id)
        }
    }
    b"glDetachShader" DETACH detach(program: u32, id: u32) {
        if !ours(id) {
            real!(DETACH(u32, u32); program, id)
        }
    }
    b"glDeleteShader" DELETE_SHADER delete_shader(id: u32) {
        state().shaders.remove(&id);
        real!(DELETE_SHADER(u32); id)
    }
    b"glLinkProgram" LINK link(program: u32) {
        let mut s = state();
        let shader = s.attached.remove(&program).and_then(|id| s.shaders.get(&id)).and_then(|x| Some((x.kind, x.source.clone()?)));
        let Some((kind, source)) = shader else {
            drop(s);
            return real!(LINK(u32); program);
        };
        s.broken.remove(&program);
        let name = hash(&[&kind.to_string(), "\n", &source]);
        let file = s.cache.as_ref().map(|d| d.join(&name)).unwrap_or_default();
        if s.known.contains(&name) && load(program, &file) {
            return;
        }
        s.known.insert(name);
        s.pending.insert(program, false);
        s.jobs.push_back(Job { program, kind, source, file });
        WORK.notify_one();
    }
    b"glGetProgramiv" PROGRAM_IV get_program(program: u32, what: u32, out: *mut i32) {
        let s = state();
        if s.pending.contains_key(&program) || s.broken.contains(&program) {
            // Azahar gardera un shader vide dans son propre cache et le refera : le nôtre l'a déjà
            *out = (what == LINK_STATUS) as i32;
        } else {
            drop(s);
            real!(PROGRAM_IV(u32, u32, *mut i32); program, what, out)
        }
    }
    b"glGetProgramBinary" GET_BINARY get_binary(program: u32, size: i32, len: *mut i32, format: *mut u32, data: *mut c_void) {
        let s = state();
        if s.pending.contains_key(&program) || s.broken.contains(&program) || size == 0 {
            if !len.is_null() {
                *len = 0;
            }
        } else {
            drop(s);
            real!(GET_BINARY(u32, i32, *mut i32, *mut u32, *mut c_void); program, size, len, format, data)
        }
    }
    b"glProgramBinary" SET_BINARY set_binary(program: u32, format: u32, data: *const c_void, size: i32) {
        real!(SET_BINARY(u32, u32, *const c_void, i32); program, format, data, size)
    }
    b"glDeleteProgram" DELETE_PROGRAM delete_program(program: u32) {
        let mut s = state();
        s.attached.remove(&program);
        if let Some(gone) = s.pending.get_mut(&program) {
            *gone = true;
            return;
        }
        s.broken.remove(&program);
        drop(s);
        real!(DELETE_PROGRAM(u32); program)
    }
    b"glUseProgram" USE use_program(program: u32) {
        CURRENT.store(program, Relaxed);
        real!(USE(u32); program)
    }
    b"glUseProgramStages" STAGES use_stages(pipeline: u32, stages: u32, program: u32) {
        let mut s = state();
        for (i, bit) in [1, 4, 2].into_iter().enumerate() {
            if stages & bit != 0 {
                s.stages[i] = program;
            }
        }
        if s.pending.contains_key(&program) || s.broken.contains(&program) {
            WAITING.store(true, Relaxed);
            return;
        }
        drop(s);
        real!(STAGES(u32, u32, u32); pipeline, stages, program)
    }
    b"glDrawArrays" DRAW_ARRAYS draw_arrays(mode: u32, first: i32, count: i32) {
        if ready() {
            real!(DRAW_ARRAYS(u32, i32, i32); mode, first, count)
        }
    }
    b"glDrawElements" DRAW_ELEMENTS draw_elements(mode: u32, count: i32, kind: u32, at: *const c_void) {
        if ready() {
            real!(DRAW_ELEMENTS(u32, i32, u32, *const c_void); mode, count, kind, at)
        }
    }
    b"glDrawElementsBaseVertex" DRAW_BASE draw_base(mode: u32, count: i32, kind: u32, at: *const c_void, base: i32) {
        if ready() {
            real!(DRAW_BASE(u32, i32, u32, *const c_void, i32); mode, count, kind, at, base)
        }
    }
    b"glDrawRangeElementsBaseVertex" DRAW_RANGE draw_range(mode: u32, start: u32, end: u32, count: i32, kind: u32, at: *const c_void, base: i32) {
        if ready() {
            real!(DRAW_RANGE(u32, u32, u32, i32, u32, *const c_void, i32); mode, start, end, count, kind, at, base)
        }
    }
    b"glBindProgramPipeline" BIND_PIPELINE bind_pipeline(pipeline: u32) {
        PIPELINE.store(pipeline, Relaxed);
        real!(BIND_PIPELINE(u32); pipeline)
    }
}

static PIPELINE: AtomicU32 = AtomicU32::new(0);

impl State {
    fn unready(&self) -> bool {
        self.stages.iter().any(|p| self.pending.contains_key(p) || self.broken.contains(p))
    }
}

/// Shader de jeu, gardé ici et jamais donné tel quel à la carte graphique.
fn ours(id: u32) -> bool {
    state().shaders.get(&id).is_some_and(|s| s.source.is_some())
}

/// Shader préparé une autre fois. Refusé (pilote changé, fichier abîmé), il sera refait.
unsafe fn load(program: u32, file: &Path) -> bool {
    let Ok(d) = std::fs::read(file) else { return false };
    let Some((format, data)) = d.split_first_chunk::<4>() else { return false };
    if SET_BINARY.load(Relaxed) == 0 || PROGRAM_IV.load(Relaxed) == 0 {
        return false;
    }
    real!(SET_BINARY(u32, u32, *const c_void, i32); program, u32::from_le_bytes(*format), data.as_ptr().cast(), data.len() as i32);
    let mut ok = 0;
    real!(PROGRAM_IV(u32, u32, *mut i32); program, LINK_STATUS, &mut ok);
    ok != 0
}

/// Vrai si le dessin qui vient a tous ses shaders. Attend un peu ceux qui manquent.
unsafe fn ready() -> bool {
    if !WAITING.load(Relaxed) || CURRENT.load(Relaxed) != 0 {
        return true;
    }
    let mut s = state();
    let started = Instant::now();
    while s.unready() && s.stages.iter().all(|p| !s.broken.contains(p)) {
        let Some(left) = s.patience.checked_sub(started.elapsed()).filter(|d| !d.is_zero()) else { break };
        s = DONE.wait_timeout(s, left).unwrap_or_else(|e| e.into_inner()).0;
    }
    s.patience = s.patience.saturating_sub(started.elapsed());
    if s.unready() {
        s.skipped += 1;
        return false;
    }
    // Azahar les a déjà donnés, mais nous les avions retenus
    WAITING.store(false, Relaxed);
    let stages = s.stages;
    drop(s);
    for (program, bit) in stages.into_iter().zip([1, 4, 2]) {
        real!(STAGES(u32, u32, u32); PIPELINE.load(Relaxed), bit, program);
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_game_shaders_are_put_aside() {
        assert!(from_game("layout (binding = 1, std140) uniform vs_data {\n bool x; };"));
        assert!(from_game("layout (binding = 2, std140) uniform fs_data {"));
        assert!(!from_game("layout(binding = 0) uniform sampler2D color_texture;"));
        assert_eq!(hash(&["a", "b"]), hash(&["ab"]));
    }
}
