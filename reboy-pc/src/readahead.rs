//! Lit le jeu à l'avance pendant la partie. Le système garde en mémoire ce qui a été lu : sur un disque dur,
//! une nouvelle scène n'attend alors plus la tête de lecture, qui arrêtait l'image à chaque chargement.

use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::Arc;

/// Mémoire laissée libre. Ce qui est lu d'avance reste disponible : Windows le jette dès qu'un programme en a besoin.
const MARGIN: u64 = 1 << 30;
const BLOCK: usize = 1 << 20;

/// Lecture en cours ; s'arrête avec la partie.
pub struct ReadAhead(Arc<AtomicBool>);

impl ReadAhead {
    pub fn start(path: &Path) -> ReadAhead {
        let stop = Arc::new(AtomicBool::new(false));
        let (flag, path) = (stop.clone(), path.to_path_buf());
        // Sans ce fil, le jeu marche quand même
        let _ = std::thread::Builder::new().name("lecture".into()).spawn(move || run(&path, &flag, free_memory()));
        ReadAhead(stop)
    }
}

impl Drop for ReadAhead {
    fn drop(&mut self) {
        self.0.store(true, Relaxed);
    }
}

/// Octets lus : tout le jeu, ou son début s'il ne tient pas en mémoire (la suite chasserait ce début).
fn run(path: &PathBuf, stop: &AtomicBool, free: u64) -> u64 {
    let Ok(mut file) = std::fs::File::open(path) else { return 0 };
    let size = file.metadata().map_or(0, |m| m.len());
    let wanted = size.min(free.saturating_sub(MARGIN));
    yield_disk();
    let started = std::time::Instant::now();
    let mut block = vec![0; BLOCK];
    let mut done = 0;
    while done < wanted && !stop.load(Relaxed) {
        match file.read(&mut block) {
            Ok(n) if n > 0 => done += n as u64,
            _ => break,
        }
    }
    if crate::bench::on() {
        eprintln!("[lecture] {} Mo sur {} en {:.1} s, mémoire libre {} Mo", done >> 20, size >> 20, started.elapsed().as_secs_f32(), free >> 20);
    }
    done
}

/// Le jeu passe toujours avant : cette lecture n'utilise le disque que quand il est libre.
#[cfg(windows)]
fn yield_disk() {
    use windows_sys::Win32::System::Threading::*;
    unsafe {
        let me = GetCurrentThread();
        SetThreadPriority(me, THREAD_MODE_BACKGROUND_BEGIN);
        // Ce mode fait aussi oublier en premier ce qui vient d'être lu, l'inverse de ce qu'on veut
        let keep = MEMORY_PRIORITY_INFORMATION { MemoryPriority: MEMORY_PRIORITY_NORMAL };
        SetThreadInformation(me, ThreadMemoryPriority, (&raw const keep).cast(), size_of_val(&keep) as u32);
    }
}

#[cfg(not(windows))]
fn yield_disk() {}

#[cfg(windows)]
fn free_memory() -> u64 {
    use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
    unsafe {
        let mut m: MEMORYSTATUSEX = std::mem::zeroed();
        m.dwLength = size_of::<MEMORYSTATUSEX>() as u32;
        if GlobalMemoryStatusEx(&mut m) == 0 { 0 } else { m.ullAvailPhys }
    }
}

#[cfg(not(windows))]
fn free_memory() -> u64 {
    let text = std::fs::read_to_string("/proc/meminfo").unwrap_or_default();
    let line = text.lines().find_map(|l| l.strip_prefix("MemAvailable:"));
    line.and_then(|l| l.trim().trim_end_matches(" kB").parse::<u64>().ok()).unwrap_or(0) << 10
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_what_fits_in_memory() {
        let path = std::env::temp_dir().join(format!("reboy-lecture-{}", std::process::id()));
        std::fs::write(&path, vec![1; BLOCK * 2 + 7]).unwrap();
        let go = AtomicBool::new(false);
        assert_eq!(run(&path, &go, 4 << 30), BLOCK as u64 * 2 + 7);
        assert_eq!(run(&path, &go, (1 << 30) + 1), BLOCK as u64);
        assert_eq!(run(&path, &go, 1 << 30), 0);
        assert_eq!(run(&path, &AtomicBool::new(true), 4 << 30), 0);
        assert!(free_memory() > 0);
        std::fs::remove_file(&path).unwrap();
    }
}
