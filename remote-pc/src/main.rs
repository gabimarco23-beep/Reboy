//! ReBoy Remote (PC) : le jeu tourne sur le téléphone, son image et son son s'affichent ici.
//!
//! - GBA / GBC : tout l'écran du jeu est sur le PC, le téléphone sert de manette.
//! - NDS : l'écran du haut est sur le PC, l'écran tactile (bas) reste sur le téléphone.
//!
//! Liaisons : Wi-Fi (même réseau), câble USB (partage de connexion USB ou adb), Bluetooth (Windows).

#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod audio;
mod bluetooth;
mod install;
mod protocol;
mod server;
mod text;

use minifb::{Key, KeyRepeat, Scale, ScaleMode, Window, WindowOptions};
use protocol::button;
use server::Shared;
use std::time::Duration;

const IDLE_W: usize = 480;
const IDLE_H: usize = 270;

fn main() {
    install::ensure_installed();
    let pc_name = pc_name();
    let (sink, _audio_device) = audio::open();
    let shared = Shared::new(pc_name.clone(), sink);

    let mut startup_errors = Vec::new();
    if let Err(e) = server::start_tcp(shared.clone()) {
        startup_errors.push(format!("Port {} occupé : ReBoy Remote est déjà ouvert ? ({e})", protocol::TCP_PORT));
    }
    if let Err(e) = server::start_discovery(shared.clone()) {
        startup_errors.push(format!("Découverte Wi-Fi indisponible ({e})"));
    }
    server::start_adb_helper(shared.clone());
    bluetooth::start(shared.clone());

    let mut window = match Window::new(
        "ReBoy Remote",
        IDLE_W,
        IDLE_H,
        WindowOptions { resize: true, scale: Scale::X2, scale_mode: ScaleMode::AspectRatioStretch, ..WindowOptions::default() },
    ) {
        Ok(w) => w,
        Err(e) => {
            eprintln!("Impossible d'ouvrir la fenêtre : {e}");
            return;
        }
    };
    // Pas de limite de minifb : on gère nous-mêmes le rythme pour afficher chaque image dès qu'elle arrive.
    window.set_target_fps(0);

    let mut idle = vec![0u32; IDLE_W * IDLE_H];
    let mut shown_serial = u64::MAX;
    let mut game_buf: Vec<u32> = Vec::new();
    let mut last_buttons = 0u16;
    let mut last_title = String::new();
    let mut idle_tick = 0u32;

    while window.is_open() && !window.is_key_pressed(Key::Escape, KeyRepeat::No) {
        // Touches du clavier → téléphone (pratique pour jouer au clavier sur le PC)
        let mask = keyboard_mask(&window);
        if mask != last_buttons {
            shared.send_buttons(mask);
            last_buttons = mask;
        }

        let (connected, last_error, adb, bt) = {
            let s = shared.status.lock().unwrap();
            (s.connected.clone(), s.last_error.clone(), s.adb, s.bluetooth.clone())
        };

        let title = match &connected {
            Some(c) => {
                let game = match c.session.as_ref() {
                    Some(s) if s.platform == 3 => "interface ReBoy".to_string(),
                    Some(s) => format!("{} ({})", s.title, s.platform_name()),
                    None => "menu".into(),
                };
                let ms = c.rtt_us as f32 / 2000.0;
                format!("ReBoy Remote · {game} · {} · {} i/s · délai réseau ≈ {ms:.0} ms", c.transport.label(), c.fps)
            }
            None => "ReBoy Remote · en attente du téléphone".into(),
        };
        if title != last_title {
            window.set_title(&title);
            last_title = title;
        }

        let in_game = {
            let frame = shared.frame.lock().unwrap();
            if frame.width > 0 && frame.pixels.len() == frame.width * frame.height {
                if frame.serial != shown_serial {
                    shown_serial = frame.serial;
                    game_buf.clone_from(&frame.pixels);
                    let (w, h) = (frame.width, frame.height);
                    drop(frame);
                    let _ = window.update_with_buffer(&game_buf, w, h);
                } else {
                    drop(frame);
                    window.update();
                }
                true
            } else {
                false
            }
        };

        if !in_game {
            shown_serial = u64::MAX;
            // Écran d'accueil, redessiné 4 fois par seconde (adresses IP, état de la liaison)
            if idle_tick % 60 == 0 {
                draw_idle(&mut idle, &pc_name, connected.as_ref(), last_error.as_deref(), adb, bt.as_ref(), &startup_errors);
                let _ = window.update_with_buffer(&idle, IDLE_W, IDLE_H);
            } else {
                window.update();
            }
            idle_tick = idle_tick.wrapping_add(1);
        } else {
            idle_tick = 0;
        }
        std::thread::sleep(Duration::from_millis(4));
    }
    shared.quit.store(true, std::sync::atomic::Ordering::Relaxed);
}

fn keyboard_mask(window: &Window) -> u16 {
    const MAP: &[(Key, u16)] = &[
        (Key::Up, button::UP),
        (Key::Down, button::DOWN),
        (Key::Left, button::LEFT),
        (Key::Right, button::RIGHT),
        (Key::X, button::A),
        (Key::Z, button::B),
        (Key::W, button::B), // clavier AZERTY : W est à la place du Z
        (Key::S, button::X),
        (Key::A, button::Y),
        (Key::Q, button::Y),
        (Key::D, button::L),
        (Key::C, button::R),
        (Key::Enter, button::START),
        (Key::Backspace, button::SELECT),
        (Key::RightShift, button::SELECT),
    ];
    MAP.iter().filter(|(k, _)| window.is_key_down(*k)).fold(0, |m, (_, b)| m | b)
}

fn draw_idle(
    buf: &mut [u32],
    pc_name: &str,
    connected: Option<&server::Connected>,
    last_error: Option<&str>,
    adb: Option<bool>,
    bt: Option<&Result<(), String>>,
    startup_errors: &[String],
) {
    const BG: u32 = 0x0d0f1a;
    const ACCENT: u32 = 0x7c5cff;
    const WHITE: u32 = 0xffffff;
    const MUTED: u32 = 0x9aa0b4;
    const OK: u32 = 0x4ade80;
    const WARN: u32 = 0xfbbf24;
    buf.fill(BG);
    let mut t = text::Canvas { buf, width: IDLE_W, height: IDLE_H };
    t.rect(0, 0, IDLE_W, 3, ACCENT);
    t.text_scaled(16, 14, "ReBoy Remote", WHITE, 2);
    t.text(16, 36, pc_name, MUTED);

    let mut y = 56;
    match connected {
        Some(c) => {
            t.text(16, y, &format!("Connecté : {} ({})", c.transport.label(), c.peer), OK);
            y += 14;
            t.text(16, y, "Lance un jeu sur le téléphone : l'image s'affichera ici.", WHITE);
        }
        None => {
            t.text(16, y, "En attente du téléphone...", WARN);
            y += 14;
            t.text(16, y, "Téléphone : Paramètres > ReBoy sur le PC", WHITE);
            y += 12;
            t.text(16, y, "ou, en jeu : menu > ReBoy Remote.", WHITE);
        }
    }
    y += 22;

    t.text(16, y, "Wi-Fi (même réseau que le téléphone)", ACCENT);
    y += 12;
    let ips = local_ips();
    if ips.is_empty() {
        t.text(24, y, "aucun réseau détecté", MUTED);
        y += 12;
    }
    for ip in ips.iter().take(3) {
        t.text(24, y, &format!("{ip}  port {}", protocol::TCP_PORT), WHITE);
        y += 12;
    }
    y += 6;
    t.text(16, y, "Câble USB", ACCENT);
    y += 12;
    t.text(24, y, "Partage de connexion USB activé sur le téléphone, ou", MUTED);
    y += 12;
    let (adb_text, adb_color) = match adb {
        None => ("adb non trouvé (facultatif)".to_string(), MUTED),
        Some(true) => ("adb : téléphone branché, prêt".to_string(), OK),
        Some(false) => ("adb : aucun téléphone (active le débogage USB)".to_string(), MUTED),
    };
    t.text(24, y, &adb_text, adb_color);
    y += 18;
    t.text(16, y, "Bluetooth (PC jumelé au téléphone)", ACCENT);
    y += 12;
    let (bt_text, bt_color) = match bt {
        Some(Ok(())) => ("prêt".to_string(), OK),
        Some(Err(e)) => (e.clone(), MUTED),
        None => ("démarrage...".to_string(), MUTED),
    };
    t.text(24, y, &bt_text, bt_color);
    y += 18;

    for e in startup_errors.iter().map(String::as_str).chain(last_error) {
        if y > IDLE_H - 24 {
            break;
        }
        t.text(16, y, e, WARN);
        y += 12;
    }
    t.text(16, IDLE_H - 14, "Clavier : flèches, X=A Z/W=B S=X A/Q=Y D=L C=R Entrée=Start", MUTED);
}

fn local_ips() -> Vec<String> {
    if_addrs::get_if_addrs()
        .map(|list| {
            list.into_iter()
                .filter(|i| !i.is_loopback())
                .filter_map(|i| match i.ip() {
                    std::net::IpAddr::V4(v4) if !v4.is_link_local() => Some(v4.to_string()),
                    _ => None,
                })
                .collect()
        })
        .unwrap_or_default()
}

fn pc_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .ok()
        .or_else(|| std::fs::read_to_string("/etc/hostname").ok().map(|s| s.trim().to_string()))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "PC".into())
}
