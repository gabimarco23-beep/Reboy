//! Mode ReboyRemote : le téléphone est la manette, et l'écran du bas de la NDS.
//!
//! L'écran part sans perte : seulement ce qui a changé depuis l'image précédente, compressé. Le téléphone
//! accuse réception de chaque image, et jamais plus de deux ne sont en route : le délai ne s'accumule pas,
//! un réseau trop lent montre juste moins d'images.

use crate::platform::{Button, Platform};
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
// Du PC vers le téléphone
const STATUS: u8 = 1;
const SCREEN: u8 = 2;
const PONG: u8 = 3;

const MAX_IN_FLIGHT: usize = 2;
/// Au-delà, l'écran repasse un moment à la définition d'origine.
const SLOW: f32 = 0.045;
const SLOW_FOR: Duration = Duration::from_secs(15);

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Command {
    Menu,
    Turbo,
}

/// Ce que le PC affiche, pour que le téléphone montre la bonne manette.
#[derive(Clone, PartialEq, Default)]
pub struct Status {
    pub platform: Option<Platform>,
    pub menu: bool,
    pub turbo: bool,
    pub title: String,
}

/// Image de l'écran du bas, en RGBA.
pub struct Shot {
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
    /// Position sur l'écran du bas, de 0 à 1.
    pub touch: Option<(f32, f32)>,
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
    commands: Vec<Command>,
    pongs: Vec<[u8; 4]>,
    status: Status,
    status_changes: u64,
    shot: Option<Shot>,
    in_flight: VecDeque<Instant>,
    delay: f32,
    slow_until: Option<Instant>,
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
        Pad { mask: st.mask | pressed, pressed, touch: st.touch.or(tap), commands: std::mem::take(&mut st.commands) }
    }

    pub fn set_status(&self, status: Status) {
        let mut st = self.lock();
        if st.status != status {
            if status.platform != Some(Platform::Nds) {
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
                    let mask = u16::from_le_bytes([a, b]) as u32 & Button::ALL.iter().fold(0, |m, b| m | b.bit());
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
                [COMMAND, 1] => st.commands.push(Command::Menu),
                [COMMAND, 2] => st.commands.push(Command::Turbo),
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
        let mut last: Option<(u32, u32, Vec<u8>)> = None;
        let mut status_sent = None;
        loop {
            let (pongs, status, shot) = {
                let mut st = self.lock();
                loop {
                    if st.owner != me {
                        return Ok(());
                    }
                    let ready = st.shot.is_some() && st.in_flight.len() < MAX_IN_FLIGHT;
                    if ready || !st.pongs.is_empty() || status_sent != Some(st.status_changes) {
                        break;
                    }
                    st = self.wake.wait(st).unwrap_or_else(|e| e.into_inner());
                }
                let status = (status_sent != Some(st.status_changes)).then(|| st.status.clone());
                status_sent = Some(st.status_changes);
                let shot = if st.in_flight.len() < MAX_IN_FLIGHT { st.shot.take() } else { None };
                (std::mem::take(&mut st.pongs), status, shot)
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
                };
                tx.send(&[&[STATUS, platform, s.menu as u8 | (s.turbo as u8) << 1][..], s.title.as_bytes()].concat())?;
            }
            if let Some(m) = shot.and_then(|s| encode(&s, &mut last)) {
                self.lock().in_flight.push_back(Instant::now());
                tx.send(&m)?;
            }
        }
    }
}

/// Message SCREEN, ou `None` si l'image est la même que la précédente.
fn encode(s: &Shot, last: &mut Option<(u32, u32, Vec<u8>)>) -> Option<Vec<u8>> {
    let rgb: Vec<u8> = s.pixels.chunks_exact(4).flat_map(|p| [p[0], p[1], p[2]]).collect();
    let old = last.as_ref().filter(|(w, h, _)| (*w, *h) == (s.width, s.height)).map(|l| &l.2);
    if old == Some(&rgb) {
        return None;
    }
    let mut out = vec![SCREEN, old.is_some() as u8];
    out.extend((s.width as u16).to_le_bytes());
    out.extend((s.height as u16).to_le_bytes());
    let mut z = ZlibEncoder::new(out, Compression::fast());
    let done = match old {
        Some(old) => z.write_all(&rgb.iter().zip(old).map(|(a, b)| a ^ b).collect::<Vec<u8>>()),
        None => z.write_all(&rgb),
    };
    done.expect("écriture en mémoire");
    *last = Some((s.width, s.height, rgb));
    Some(z.finish().expect("écriture en mémoire"))
}

#[cfg(test)]
mod tests {
    use super::*;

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
        let shot = |v| Shot { width: 4, height: 2, pixels: vec![v; 32] };
        let mut last = None;
        assert_eq!(encode(&shot(9), &mut last).unwrap()[1], 0);
        assert!(encode(&shot(9), &mut last).is_none());
        assert_eq!(encode(&shot(7), &mut last).unwrap()[1], 1);
    }
}
