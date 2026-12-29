//! Mesure de fluidité, pour les développeurs : `REBOY_BENCH=1 reboy --shot <jeu> <image.png> <images>`.
//! Appuie sur A de temps en temps pour avancer dans le jeu, puis écrit, par tranche de 30 secondes
//! de jeu, le temps entre deux images et celui passé dans le moteur.

use std::sync::{LazyLock, Mutex};
use std::time::{Duration, Instant};

pub const PART: u64 = 1800;
static ON: LazyLock<bool> = LazyLock::new(|| std::env::var_os("REBOY_BENCH").is_some());

#[derive(Default)]
struct Bench {
    last: Option<Instant>,
    between: Vec<f32>,
    core: Vec<f32>,
    part: u64,
}

static BENCH: Mutex<Bench> = Mutex::new(Bench { last: None, between: Vec::new(), core: Vec::new(), part: 0 });

pub fn on() -> bool {
    *ON
}

/// A enfoncé un instant toutes les secondes.
pub fn press(frame: u64) -> bool {
    on() && frame > 300 && frame % 60 < 5
}

/// Une image de la fenêtre vient d'être préparée : `core` = temps passé dans le moteur, `frames` = images du jeu.
pub fn record(core: Duration, frames: u64) {
    if !on() {
        return;
    }
    let mut b = BENCH.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    if let Some(last) = b.last.replace(now) {
        b.between.push((now - last).as_secs_f32() * 1000.0);
        b.core.push(core.as_secs_f32() * 1000.0);
    }
    if frames / PART > b.part {
        b.part = frames / PART;
        let seconds = b.between.iter().sum::<f32>() / 1000.0;
        let slow = |ms: f32| b.between.iter().filter(|t| **t > ms).count();
        eprintln!(
            "[mesure] images {}-{} : {:.1} img/s de jeu ; entre deux images (ms) {} ; moteur (ms) {} ; plus de 25 ms : {}, plus de 50 ms : {}, plus de 100 ms : {}",
            (b.part - 1) * PART, b.part * PART, PART as f32 / seconds, spread(&b.between), spread(&b.core), slow(25.0), slow(50.0), slow(100.0),
        );
        *b = Bench { part: b.part, ..Default::default() };
    }
}

fn spread(times: &[f32]) -> String {
    let mut t = times.to_vec();
    t.sort_by(f32::total_cmp);
    let at = |p: f32| t.get(((t.len() as f32 * p) as usize).min(t.len().saturating_sub(1))).copied().unwrap_or(0.0);
    format!("médiane {:.1}, 95 % {:.1}, 99 % {:.1}, pire {:.1}", at(0.5), at(0.95), at(0.99), at(1.0))
}
