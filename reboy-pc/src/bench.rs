//! Mesure de fluidité, pour les développeurs : `REBOY_BENCH=1 reboy --shot <jeu> <image.png> <images>`.
//! Appuie sur A de temps en temps pour avancer dans le jeu, puis écrit, par tranche de 30 secondes
//! de jeu, le temps entre deux images, celui passé dans le moteur et chaque arrêt avec sa cause.
//!
//! `REBOY_BENCH=<fichier>` suit un scénario à la place, une ligne par action : `<début> <fin> <touche>`
//! (appuis répétés), `<début> <fin> +<touche>` (maintenue), `<image> save`, `<image> load`.

use crate::platform::Button;
use crate::session::Command;
use std::ffi::{c_void, CStr};
use std::sync::atomic::{AtomicU32, AtomicU64, AtomicUsize, Ordering::Relaxed};
use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};

pub const PART: u64 = 1800;
/// Emplacement de sauvegarde rapide des scénarios.
const SLOT: usize = 9;

enum Action {
    Press(Button),
    Hold(Button),
    Save,
    Load,
}

struct Line {
    from: u64,
    to: u64,
    action: Action,
}

static SCRIPT: LazyLock<Option<Vec<Line>>> = LazyLock::new(|| {
    let v = std::env::var("REBOY_BENCH").ok()?;
    Some(match std::fs::read_to_string(&v) {
        Ok(text) => text.lines().filter_map(line).collect(),
        Err(_) => vec![Line { from: 300, to: u64::MAX, action: Action::Press(Button::A) }],
    })
});

fn line(text: &str) -> Option<Line> {
    let w: Vec<&str> = text.split_whitespace().collect();
    let from = w.first()?.parse().ok()?;
    match w[1..] {
        ["save"] => Some(Line { from, to: from, action: Action::Save }),
        ["load"] => Some(Line { from, to: from, action: Action::Load }),
        [to, name] => {
            let hold = name.strip_prefix('+');
            let b = button(hold.unwrap_or(name))?;
            Some(Line { from, to: to.parse().ok()?, action: if hold.is_some() { Action::Hold(b) } else { Action::Press(b) } })
        }
        _ => None,
    }
}

fn button(name: &str) -> Option<Button> {
    use Button::*;
    [("A", A), ("B", B), ("X", X), ("Y", Y), ("L", L), ("R", R), ("Start", Start), ("Select", Select), ("Up", Up), ("Down", Down), ("Left", Left), ("Right", Right)]
        .into_iter()
        .find_map(|(n, b)| (n == name).then_some(b))
}

#[derive(Default)]
struct Bench {
    last: Option<Instant>,
    between: Vec<f32>,
    core: Vec<f32>,
    /// Rafraîchissements sans nouvelle image, et avec plusieurs.
    none: u32,
    many: u32,
    /// Images où des dessins attendaient leur shader, et ces dessins.
    partial: u32,
    skipped: u32,
    part: u64,
    commanded: Option<u64>,
}

static BENCH: Mutex<Bench> = Mutex::new(Bench { last: None, between: Vec::new(), core: Vec::new(), none: 0, many: 0, partial: 0, skipped: 0, part: 0, commanded: None });

pub fn on() -> bool {
    SCRIPT.is_some()
}

/// Imite une carte graphique lente : `REBOY_SHADER_MS=<durée>` de plus par shader, pendant une mesure.
pub fn shader_delay() -> Duration {
    static MS: LazyLock<u64> = LazyLock::new(|| std::env::var("REBOY_SHADER_MS").ok().and_then(|v| v.parse().ok()).unwrap_or(0));
    Duration::from_millis(if on() { *MS } else { 0 })
}

/// Touches enfoncées à cette image : un instant toutes les secondes pour un appui répété.
pub fn buttons(frame: u64) -> u32 {
    let lines = SCRIPT.iter().flatten().filter(|l| (l.from..l.to).contains(&frame));
    lines.fold(0, |mask, l| match l.action {
        Action::Press(b) if frame % 60 < 5 => mask | b.bit(),
        Action::Hold(b) => mask | b.bit(),
        _ => mask,
    })
}

pub fn command(frame: u64) -> Option<Command> {
    let l = SCRIPT.iter().flatten().find(|l| l.from == frame && matches!(l.action, Action::Save | Action::Load))?;
    let mut b = BENCH.lock().unwrap_or_else(|e| e.into_inner());
    if b.commanded.replace(frame) == Some(frame) {
        return None;
    }
    Some(if matches!(l.action, Action::Save) { Command::SaveState(SLOT) } else { Command::LoadState(SLOT) })
}

// Temps passé par le moteur à faire préparer des shaders par le pilote : ses fonctions OpenGL sont chronométrées.
static SHADERS: AtomicU32 = AtomicU32::new(0);
static SHADER_NS: AtomicU64 = AtomicU64::new(0);
static COMPILE: AtomicUsize = AtomicUsize::new(0);
static LINK: AtomicUsize = AtomicUsize::new(0);
static CREATE: AtomicUsize = AtomicUsize::new(0);
static STATUS: AtomicUsize = AtomicUsize::new(0);
static BINARY: AtomicUsize = AtomicUsize::new(0);

type One = unsafe extern "system" fn(u32);
type Create = unsafe extern "system" fn(u32, i32, *const *const i8) -> u32;
type Status = unsafe extern "system" fn(u32, u32, *mut i32);
type Binary = unsafe extern "system" fn(u32, u32, *const c_void, i32);

fn timed<T>(count: u32, f: impl FnOnce() -> T) -> T {
    let t = Instant::now();
    let r = f();
    SHADER_NS.fetch_add(t.elapsed().as_nanos() as u64, Relaxed);
    SHADERS.fetch_add(count, Relaxed);
    r
}

unsafe extern "system" fn compile(s: u32) {
    let f = std::mem::transmute::<usize, One>(COMPILE.load(Relaxed));
    timed(1, || f(s))
}

unsafe extern "system" fn link(p: u32) {
    let f = std::mem::transmute::<usize, One>(LINK.load(Relaxed));
    timed(1, || f(p))
}

unsafe extern "system" fn create(kind: u32, n: i32, text: *const *const i8) -> u32 {
    let f = std::mem::transmute::<usize, Create>(CREATE.load(Relaxed));
    timed(1, || f(kind, n, text))
}

/// Attend la fin de la préparation, si le pilote la fait à part.
unsafe extern "system" fn status(p: u32, what: u32, out: *mut i32) {
    let f = std::mem::transmute::<usize, Status>(STATUS.load(Relaxed));
    timed(0, || f(p, what, out))
}

unsafe extern "system" fn binary(p: u32, format: u32, data: *const c_void, len: i32) {
    let f = std::mem::transmute::<usize, Binary>(BINARY.load(Relaxed));
    timed(1, || f(p, format, data, len))
}

/// Pendant une mesure, remplace les fonctions qui préparent les shaders par les mêmes, chronométrées.
pub fn watch(name: &CStr, p: *const c_void) -> *const c_void {
    if !on() || p.is_null() {
        return p;
    }
    let (slot, ours) = match name.to_bytes() {
        b"glCompileShader" => (&COMPILE, compile as One as *const c_void),
        b"glLinkProgram" => (&LINK, link as One as *const c_void),
        b"glCreateShaderProgramv" => (&CREATE, create as Create as *const c_void),
        b"glGetProgramiv" => (&STATUS, status as Status as *const c_void),
        b"glProgramBinary" => (&BINARY, binary as Binary as *const c_void),
        _ => return p,
    };
    slot.store(p as usize, Relaxed);
    ours
}

/// Une image de la fenêtre vient d'être préparée : `core` = temps passé dans le moteur, `frames` = images du jeu,
/// `steps` = celles calculées cette fois.
pub fn record(core: Duration, frames: u64, steps: u32) {
    if !on() {
        return;
    }
    let (skipped, pending) = crate::shaders::report();
    let (shaders, shader_ms) = (SHADERS.swap(0, Relaxed), SHADER_NS.swap(0, Relaxed) as f32 / 1e6);
    let mut b = BENCH.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    if let Some(last) = b.last.replace(now) {
        let (between, core) = ((now - last).as_secs_f32() * 1000.0, core.as_secs_f32() * 1000.0);
        b.between.push(between);
        b.core.push(core);
        b.none += (steps == 0) as u32;
        b.many += (steps > 1) as u32;
        b.skipped += skipped;
        b.partial += (skipped > 0) as u32;
        if between > 40.0 {
            eprintln!("[arrêt] image {frames} : {between:.0} ms, dont moteur {core:.0} ms, dont {shaders} shaders {shader_ms:.0} ms ; {pending} shaders en arrière-plan");
        }
    }
    if frames / PART > b.part {
        b.part = frames / PART;
        let seconds = b.between.iter().sum::<f32>() / 1000.0;
        let slow = |ms: f32| b.between.iter().filter(|t| **t > ms).count();
        eprintln!(
            "[mesure] images {}-{} : {:.1} img/s de jeu ; entre deux images (ms) {} ; moteur (ms) {} ; plus de 25 ms : {}, plus de 50 ms : {}, plus de 100 ms : {} ; sans nouvelle image : {}, plusieurs à la fois : {} ; images incomplètes : {} ({} dessins)",
            (b.part - 1) * PART, b.part * PART, PART as f32 / seconds, spread(&b.between), spread(&b.core), slow(25.0), slow(50.0), slow(100.0), b.none, b.many, b.partial, b.skipped,
        );
        *b = Bench { last: b.last, part: b.part, commanded: b.commanded, ..Default::default() };
    }
}

fn spread(times: &[f32]) -> String {
    let mut t = times.to_vec();
    t.sort_by(f32::total_cmp);
    let at = |p: f32| t.get(((t.len() as f32 * p) as usize).min(t.len().saturating_sub(1))).copied().unwrap_or(0.0);
    format!("médiane {:.1}, 95 % {:.1}, 99 % {:.1}, pire {:.1}", at(0.5), at(0.95), at(0.99), at(1.0))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_a_script() {
        assert!(matches!(line("10 20 A"), Some(Line { from: 10, to: 20, action: Action::Press(Button::A) })));
        assert!(matches!(line("10 20 +Up"), Some(Line { action: Action::Hold(Button::Up), .. })));
        assert!(matches!(line("7000 save"), Some(Line { from: 7000, action: Action::Save, .. })));
        assert!(line("# note").is_none() && line("").is_none() && line("1 2 Zut").is_none());
    }
}
