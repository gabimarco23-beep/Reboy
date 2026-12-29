//! Mode ReboyRemote : le téléphone est la manette, et l'écran du bas de la NDS ou tout l'écran du jeu avec
//! le son, comme la manette de la Wii U.
//!
//! L'écran part sans perte : seulement ce qui a changé depuis l'image précédente, compressé. Quand tout le
//! jeu est sur le téléphone, les images trop lourdes partent en JPEG. Le téléphone accuse réception de chaque image, et jamais plus de deux ne sont en route : le délai ne s'accumule pas,
//! un réseau trop lent montre juste moins d'images.

use crate::audio::Resampler;
use crate::platform::Platform;
use crate::sync::{Receiver, Sender};
use flate2::{write::ZlibEncoder, Compression};
use std::collections::VecDeque;
use std::io::{self, Write};
use std::sync::{Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

// Du téléphone vers le PC
const BUTTONS: u8 = 1;
const TOUCH: u8 = 2;
const ACK: u8 = 3;
const COMMAND: u8 = 4;
const PING: u8 = 5;
const MODE: u8 = 6;
const STICKS: u8 = 7;
const TEXT: u8 = 8;
// Du PC vers le téléphone
const STATUS: u8 = 1;
const SCREEN: u8 = 2;
const PONG: u8 = 3;
const SOUND: u8 = 4;

/// Bit de STATUS : ce PC sait envoyer tout le jeu. Un téléphone ne demande MODE qu'après l'avoir vu, et
/// ne reçoit SOUND et les images entières qu'après l'avoir demandé : les versions d'avant restent compatibles.
const CAN_PLAY_ON_PHONE: u8 = 4;
/// Ce PC comprend STICKS et TEXT ; un plus ancien coupe la liaison en les recevant.
const STICKS_AND_TEXT: u8 = 8;
/// Le jeu attend un texte : le téléphone montre son clavier.
const WANTS_TEXT: u8 = 16;
// Drapeaux de SCREEN ; sans GAME ni WINDOW, c'est l'écran du bas
const DELTA: u8 = 1;
const GAME: u8 = 2;
const WINDOW: u8 = 4;
const JPEG: u8 = 8;

pub const SOUND_RATE: f64 = 48_000.0;
/// Son pas encore parti (0,15 s, stéréo) : au-delà, le réseau ne suit pas et on repart de zéro.
const SOUND_MAX: usize = 48_000 * 2 * 15 / 100;
/// Image sans perte trop lourde pour un Wi-Fi ordinaire à 60 images par seconde.
const HEAVY: usize = 90_000;
const JPEG_FOR: Duration = Duration::from_secs(2);
const JPEG_QUALITY: u8 = 88;

const MAX_IN_FLIGHT: usize = 2;
/// Au-delà, l'écran repasse un moment à la définition d'origine.
const SLOW: f32 = 0.045;
const SLOW_FOR: Duration = Duration::from_secs(15);

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Command {
    Menu,
    Turbo,
    /// Wii U : passer de la télé au GamePad, ou l'inverse.
    Screen,
}

/// Ce que le PC affiche, pour que le téléphone montre la bonne manette.
#[derive(Clone, PartialEq, Default)]
pub struct Status {
    pub platform: Option<Platform>,
    pub menu: bool,
    pub turbo: bool,
    /// Le jeu attend un texte.
    pub typing: bool,
    pub title: String,
}

/// Ce que montre une image.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum View {
    Bottom,
    Game,
    /// Toute la fenêtre de ReBoy : choix d'un jeu, menus.
    Window,
}

/// Image en RGBA.
pub struct Shot {
    pub view: View,
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

/// Touches du téléphone depuis la dernière lecture.
#[derive(Default)]
pub struct Pad {
    pub mask: u32,
    /// Boutons appuyés depuis la dernière lecture.
    pub pressed: u32,
    /// Position de 0 à 1, sur l'écran du bas (NDS, 3DS) ou sur l'image entière.
    pub touch: Option<(f32, f32)>,
    /// Sticks gauche x, y puis droit x, y, de -127 à 127, y vers le bas (3DS).
    pub sticks: [i8; 4],
    /// Tapé sur le téléphone ; « \u{8} » efface, « \n » valide.
    pub text: String,
    pub commands: Vec<Command>,
}

#[derive(Default)]
struct State {
    /// Numéro de la connexion en cours ; 0 = aucune.
    owner: u64,
    last_owner: u64,
    name: String,
    mask: u32,
    pressed: u32,
    touch: Option<(f32, f32)>,
    /// Toucher plus court qu'une image : gardé pour qu'un appui rapide ne se perde pas.
    tap: Option<(f32, f32)>,
    sticks: [i8; 4],
    text: String,
    commands: Vec<Command>,
    pongs: Vec<[u8; 4]>,
    status: Status,
    status_changes: u64,
    shot: Option<Shot>,
    in_flight: VecDeque<Instant>,
    delay: f32,
    slow_until: Option<Instant>,
    /// Tout le jeu est sur le téléphone.
    full: bool,
    sound: Vec<i16>,
    resampler: Resampler,
}

#[derive(Default)]
pub struct Hub {
    state: Mutex<State>,
    wake: Condvar,
}

impl Hub {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Nom du téléphone qui sert de manette.
    pub fn connected(&self) -> Option<String> {
        let st = self.lock();
        (st.owner != 0).then(|| st.name.clone())
    }

    pub fn take(&self) -> Pad {
        let mut st = self.lock();
        let pressed = std::mem::take(&mut st.pressed);
        let tap = st.tap.take();
        Pad { mask: st.mask | pressed, pressed, touch: st.touch.or(tap), sticks: st.sticks, text: std::mem::take(&mut st.text), commands: std::mem::take(&mut st.commands) }
    }

    pub fn set_status(&self, status: Status) {
        let mut st = self.lock();
        if st.status != status {
            if !status.platform.is_some_and(Platform::dual_screen) || status.menu != st.status.menu {
                st.shot = None;
            }
            st.status = status;
            st.status_changes += 1;
            drop(st);
            self.wake.notify_all();
        }
    }

    /// Définition voulue pour l'écran du bas (1 = 256 × 192, 2 = 512 × 384) ; `None` = rien à envoyer.
    pub fn screen_scale(&self) -> Option<u32> {
        let st = self.lock();
        (st.owner != 0).then(|| if st.slow_until.is_some_and(|t| t > Instant::now()) { 1 } else { 2 })
    }

    /// Tout le jeu et son son sont sur le téléphone.
    pub fn full(&self) -> bool {
        self.lock().full
    }

    /// Son du jeu, stéréo entrelacé.
    pub fn play(&self, data: &[i16], rate: f64) {
        let mut st = self.lock();
        if !st.full || rate <= 0.0 {
            return;
        }
        let State { sound, resampler, .. } = &mut *st;
        if sound.len() > SOUND_MAX {
            sound.clear();
        }
        resampler.run(data, rate / SOUND_RATE, |s| sound.extend(s.map(|v| (v * 32768.0) as i16)));
        drop(st);
        self.wake.notify_all();
    }

    pub fn show(&self, shot: Shot) {
        self.lock().shot = Some(shot); // une image pas encore partie est remplacée par la plus récente
        self.wake.notify_all();
    }

    /// Sert une connexion jusqu'à sa fin. Un nouveau téléphone prend la place du précédent.
    pub(crate) fn serve(&self, name: &str, tx: Sender, mut rx: Receiver, wake_ui: &(dyn Fn() + Send + Sync), allowed: &dyn Fn() -> bool) -> io::Result<()> {
        let me = {
            let mut st = self.lock();
            let me = st.last_owner + 1;
            *st = State { owner: me, last_owner: me, name: name.to_string(), status: std::mem::take(&mut st.status), status_changes: st.status_changes, ..Default::default() };
            me
        };
        self.wake.notify_all();
        wake_ui();
        let result = std::thread::scope(|s| {
            s.spawn(|| {
                if self.send_all(me, tx).is_err() {
                    self.release(me);
                }
            });
            let r = self.receive_all(me, &mut rx, wake_ui, allowed);
            self.release(me);
            rx.close();
            r
        });
        wake_ui();
        result
    }

    /// Plus personne à la manette : aucun bouton ne doit rester appuyé.
    fn release(&self, me: u64) {
        let mut st = self.lock();
        if st.owner == me {
            *st = State { last_owner: me, status: std::mem::take(&mut st.status), status_changes: st.status_changes, ..Default::default() };
        }
        drop(st);
        self.wake.notify_all();
    }

    fn receive_all(&self, me: u64, rx: &mut Receiver, wake_ui: &(dyn Fn() + Send + Sync), allowed: &dyn Fn() -> bool) -> io::Result<()> {
        loop {
            let m = rx.receive()?;
            let mut st = self.lock();
            if st.owner != me {
                return Ok(());
            }
            match m[..] {
                [BUTTONS, a, b] => {
                    let mask = u16::from_le_bytes([a, b]) as u32;
                    st.pressed |= mask & !st.mask;
                    st.mask = mask;
                }
                [TOUCH, down, x0, x1, y0, y1] => {
                    let f = |a, b| u16::from_le_bytes([a, b]) as f32 / 65536.0;
                    let pos = (f(x0, x1), f(y0, y1));
                    st.touch = (down != 0).then_some(pos);
                    if down != 0 {
                        st.tap = Some(pos);
                    }
                }
                [STICKS, a, b, c, d] => st.sticks = [a, b, c, d].map(|v| v as i8),
                [TEXT, ref t @ ..] => {
                    // Personne ne lit : on ne garde pas tout
                    if st.text.len() < 4096 {
                        let t = std::str::from_utf8(t).map_err(|_| io::ErrorKind::InvalidData)?;
                        st.text += t;
                    }
                }
                [ACK] => {
                    if let Some(t) = st.in_flight.pop_front() {
                        st.delay = st.delay * 0.9 + t.elapsed().as_secs_f32() * 0.1;
                        if st.delay > SLOW {
                            st.slow_until = Some(Instant::now() + SLOW_FOR);
                            st.delay = 0.0;
                        }
                    }
                    drop(st);
                    self.wake.notify_all();
                    continue; // rien à montrer sur le PC
                }
                [MODE, full] => {
                    st.full = full != 0;
                    st.shot = None;
                    st.sound.clear();
                }
                [COMMAND, 1] => st.commands.push(Command::Menu),
                [COMMAND, 2] => st.commands.push(Command::Turbo),
                [COMMAND, 3] => st.commands.push(Command::Screen),
                [PING, a, b, c, d] => {
                    st.pongs.push([a, b, c, d]);
                    drop(st);
                    if !allowed() {
                        return Ok(());
                    }
                    self.wake.notify_all();
                    continue;
                }
                _ => return Err(io::ErrorKind::InvalidData.into()),
            }
            drop(st);
            wake_ui();
        }
    }

    fn send_all(&self, me: u64, mut tx: Sender) -> io::Result<()> {
        let mut encoder = Encoder::default();
        let mut status_sent = None;
        loop {
            let (pongs, status, sound, shot, slow) = {
                let mut st = self.lock();
                loop {
                    if st.owner != me {
                        return Ok(());
                    }
                    let ready = st.shot.is_some() && st.in_flight.len() < MAX_IN_FLIGHT;
                    if ready || !st.pongs.is_empty() || !st.sound.is_empty() || status_sent != Some(st.status_changes) {
                        break;
                    }
                    st = self.wake.wait(st).unwrap_or_else(|e| e.into_inner());
                }
                let status = (status_sent != Some(st.status_changes)).then(|| st.status.clone());
                status_sent = Some(st.status_changes);
                let shot = if st.in_flight.len() < MAX_IN_FLIGHT { st.shot.take() } else { None };
                let slow = st.slow_until.is_some_and(|t| t > Instant::now());
                (std::mem::take(&mut st.pongs), status, std::mem::take(&mut st.sound), shot, slow)
            };
            for p in pongs {
                tx.send(&[&[PONG][..], &p].concat())?;
            }
            if let Some(s) = status {
                let platform = match s.platform {
                    None => 0,
                    Some(Platform::Gba) => 1,
                    Some(Platform::Gbc) => 2,
                    Some(Platform::Nds) => 3,
                    Some(Platform::Rpgm) => 4,
                    Some(Platform::N3ds) => 5,
                    Some(Platform::WiiU) => 6,
                    Some(Platform::N64) => 7,
                };
                tx.send(&[&[STATUS, platform, s.menu as u8 | (s.turbo as u8) << 1 | CAN_PLAY_ON_PHONE | STICKS_AND_TEXT | s.typing as u8 * WANTS_TEXT][..], s.title.as_bytes()].concat())?;
            }
            if !sound.is_empty() {
                tx.send(&std::iter::once(SOUND).chain(sound.iter().flat_map(|s| s.to_le_bytes())).collect::<Vec<u8>>())?;
            }
            if let Some(m) = shot.and_then(|s| encoder.encode(&s, slow)) {
                self.lock().in_flight.push_back(Instant::now());
                tx.send(&m)?;
            }
        }
    }
}

#[derive(Default)]
struct Encoder {
    /// Dernière image envoyée, et si le téléphone l'a reçue sans perte (il peut alors en partir).
    last: Option<(View, u32, u32, Vec<u8>, bool)>,
    jpeg_until: Option<Instant>,
}

impl Encoder {
    /// Message SCREEN, ou `None` si l'image est la même que la précédente.
    fn encode(&mut self, s: &Shot, slow: bool) -> Option<Vec<u8>> {
        let rgb: Vec<u8> = s.pixels.chunks_exact(4).flat_map(|p| [p[0], p[1], p[2]]).collect();
        let old = self.last.take().filter(|(v, w, h, ..)| (*v, *w, *h) == (s.view, s.width, s.height));
        let same = old.as_ref().is_some_and(|o| o.3 == rgb);
        // Une image fixe envoyée en JPEG est ensuite renvoyée sans perte : les textes restent nets
        if same && (old.as_ref().is_some_and(|o| o.4) || self.jpeg_until.is_some_and(|t| t > Instant::now())) {
            self.last = old;
            return None;
        }
        let header = |flags: u8| {
            let view = match s.view {
                View::Bottom => 0,
                View::Game => GAME,
                View::Window => WINDOW,
            };
            let mut out = vec![SCREEN, view | flags];
            out.extend((s.width as u16).to_le_bytes());
            out.extend((s.height as u16).to_le_bytes());
            out
        };
        let now = Instant::now();
        let mut out = None;
        // L'écran d'une NDS reste petit ; celui du GamePad de la Wii U est trop lourd pour partir toujours sans perte
        let light = same || (s.view == View::Bottom && s.width <= 512);
        if light || !(slow || self.jpeg_until.is_some_and(|t| t > now)) {
            let old = old.as_ref().filter(|o| o.4).map(|o| &o.3);
            let mut z = ZlibEncoder::new(header(old.is_some() as u8 * DELTA), Compression::fast());
            let done = match old {
                Some(old) => z.write_all(&rgb.iter().zip(old).map(|(a, b)| a ^ b).collect::<Vec<u8>>()),
                None => z.write_all(&rgb),
            };
            done.expect("écriture en mémoire");
            let m = z.finish().expect("écriture en mémoire");
            if light || m.len() <= HEAVY {
                out = Some(m);
            } else {
                self.jpeg_until = Some(now + JPEG_FOR);
            }
        }
        let exact = out.is_some();
        if out.is_none() {
            let mut m = header(JPEG);
            let mut e = jpeg_encoder::Encoder::new(&mut m, JPEG_QUALITY);
            // Couleurs à la pleine définition : sinon les petits textes bavent
            e.set_sampling_factor(jpeg_encoder::SamplingFactor::F_1_1);
            if let Err(e) = e.encode(&rgb, s.width as u16, s.height as u16, jpeg_encoder::ColorType::Rgb) {
                eprintln!("Image pour le téléphone : {e}");
                return None;
            }
            out = Some(m);
        }
        self.last = Some((s.view, s.width, s.height, rgb, exact));
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::platform::Button;

    #[test]
    fn short_presses_are_never_lost() {
        let h = Hub::default();
        {
            let mut st = h.lock();
            st.pressed = Button::A.bit(); // appuyé puis relâché avant la lecture
            st.tap = Some((0.5, 0.5));
        }
        let p = h.take();
        assert_eq!((p.mask, p.pressed, p.touch), (Button::A.bit(), Button::A.bit(), Some((0.5, 0.5))));
        let p = h.take();
        assert_eq!((p.mask, p.pressed, p.touch), (0, 0, None));
    }

    #[test]
    fn unchanged_screen_is_not_sent() {
        let shot = |v| Shot { view: View::Bottom, width: 4, height: 2, pixels: vec![v; 32] };
        let mut e = Encoder::default();
        assert_eq!(e.encode(&shot(9), false).unwrap()[1], 0);
        assert!(e.encode(&shot(9), false).is_none());
        assert_eq!(e.encode(&shot(7), false).unwrap()[1], DELTA);
    }

    #[test]
    fn heavy_images_are_sent_as_jpeg() {
        let mut x = 1u32;
        let mut noise = || {
            x = x.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (x >> 24) as u8
        };
        let mut shot = |view| Shot { view, width: 256, height: 192, pixels: (0..256 * 192 * 4).map(|_| noise()).collect() };
        let mut e = Encoder::default();
        // L'écran du bas reste toujours sans perte
        assert_eq!(e.encode(&shot(View::Bottom), true).unwrap()[1], 0);
        let game = shot(View::Game);
        assert_eq!(e.encode(&game, false).unwrap()[1], GAME | JPEG);
        assert!(e.encode(&game, false).is_none());
        // Image fixe : renvoyée sans perte un peu après, entière puisque le téléphone n'a que le JPEG
        e.jpeg_until = None;
        assert_eq!(e.encode(&game, false).unwrap()[1], GAME);
        assert!(e.encode(&game, false).is_none());
    }
}
