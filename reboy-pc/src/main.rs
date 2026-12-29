#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
//! ReBoy pour PC : l'ordinateur fait tourner les jeux GBA, GBC, NDS, 3DS, N64, RPG Maker et Wii U.
//!
//! Usage : `reboy [jeu]`
//!         `reboy --shot <jeu> <image.png> [images]` : lance le jeu, enregistre son image et quitte
//!         (sert aux tests automatiques) ;
//!         `reboy --tour <dossier> <images> <jeu>…` : pareil avec plusieurs jeux à la suite, sans fermer ;
//!         `reboy --check` : ouvre le moteur de chaque console, affiche sa version et quitte ;
//!         `reboy --sync-test <code>` : partage les sauvegardes sans fenêtre (tests avec le code du téléphone).

mod app;
mod audio;
mod background;
mod bench;
#[cfg(windows)]
mod bluetooth;
mod cast;
mod covers;
mod gl_worker;
mod input;
mod library;
mod libretro;
mod n3ds;
mod pad;
mod platform;
mod readahead;
mod rpgm;
mod rpgsave;
mod saves;
mod session;
mod shaders;
mod settings;
mod stretch;
mod sync;
mod ui;
mod video;
mod wallpaper;

use eframe::egui;
use std::path::PathBuf;

fn main() -> std::process::ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().is_some_and(|a| a == "--check") {
        return check_cores();
    }
    if args.first().is_some_and(|a| a == "--help" || a == "-h") {
        println!("reboy [jeu]\nreboy --shot <jeu> <image.png> [images]\nreboy --tour <dossier> <images> <jeu>…\nreboy --check");
        return 0.into();
    }
    if let [flag, code] = &args[..] {
        if flag == "--sync-test" {
            return sync_test(code);
        }
    }
    let start = if args.first().is_some_and(|a| a == "--tour") {
        let [_, dir, frames, games @ ..] = &args[..] else {
            eprintln!("reboy --tour <dossier> <images> <jeu>…");
            return 2.into();
        };
        let dir = std::path::absolute(dir).unwrap_or(PathBuf::from(dir));
        let shots = games.iter().enumerate().map(|(i, g)| (g.into(), dir.join(format!("{}.png", i + 1)))).collect();
        app::Start::Shots { shots, frames: frames.parse().unwrap_or(120) }
    } else if args.first().is_some_and(|a| a == "--shot") {
        let (Some(game), Some(out)) = (args.get(1), args.get(2)) else {
            eprintln!("reboy --shot <jeu> <image.png> [images]");
            return 2.into();
        };
        let frames = args.get(3).and_then(|n| n.parse().ok()).unwrap_or(120);
        app::Start::Shots { shots: [(game.into(), std::path::absolute(out).unwrap_or(PathBuf::from(out)))].into(), frames }
    } else if let Some(game) = args.first() {
        app::Start::Game(game.into())
    } else {
        app::Start::Home
    };

    let root = saves::root();
    let settings = settings::Settings::load(&root);
    let mut viewport = egui::ViewportBuilder::default()
        .with_title("ReBoy")
        .with_app_id("reboy")
        // Tient, avec sa barre de titre et celle de Windows, sur un écran de 1366 × 768
        .with_inner_size([1100.0, 640.0])
        .with_min_inner_size([640.0, 440.0])
        .with_icon(ui::icon());
    if settings.fullscreen && !matches!(start, app::Start::Shots { .. }) {
        viewport = viewport.with_fullscreen(true);
    }
    let options = eframe::NativeOptions { viewport, centered: true, renderer: eframe::Renderer::Glow, ..Default::default() };
    let failed = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    let flag = failed.clone();
    let result = eframe::run_native("ReBoy", options, Box::new(move |cc| Ok(Box::new(app::App::new(cc, root, settings, start, flag)?))));
    if let Err(e) = result {
        let msg = format!("ReBoy n'a pas pu ouvrir sa fenêtre : {e}\n\nMets à jour le pilote de ta carte graphique (OpenGL 3.3 est nécessaire).");
        eprintln!("{msg}");
        #[cfg(windows)]
        rfd::MessageDialog::new().set_title("ReBoy").set_level(rfd::MessageLevel::Error).set_description(msg).show();
        return 1.into();
    }
    (failed.load(std::sync::atomic::Ordering::Relaxed) as u8).into()
}

fn sync_test(code: &str) -> std::process::ExitCode {
    let sync = sync::SaveSync::new(&saves::root(), || {});
    sync.pair_with(code.to_string());
    if let Some(e) = sync.error() {
        eprintln!("{e}");
        return 1.into();
    }
    // Fichier « jeu-ouvert » : le test y écrit la sauvegarde du jeu qu'il fait semblant de lancer
    loop {
        let open = std::fs::read_to_string(saves::root().join("jeu-ouvert")).ok();
        sync.set_running(open.map(PathBuf::from).as_deref());
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
}

fn check_cores() -> std::process::ExitCode {
    let mut ok = true;
    for p in platform::Platform::ALL {
        match session::find_core(p).ok_or("absent".to_string()).and_then(|c| libretro::core_version(&c)) {
            Ok(v) => eprintln!("{} : {v}", p.name()),
            Err(e) => {
                ok = false;
                eprintln!("{} : {e}", p.name());
            }
        }
    }
    (!ok as u8).into()
}
