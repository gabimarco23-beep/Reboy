//! Réception d'un jeu qui tourne sur le téléphone (« Diffusion sur le PC » dans ReBoy mobile) : ReBoy PC
//! l'affiche avec ses filtres, joue le son, et prête son clavier et ses manettes.
//! Protocole : docs/remote-protocol.md, le même que l'ancien logiciel ReBoy Remote.
//!
//! N'écoute que si le joueur a activé l'option : ce protocole ne demande pas de code d'association.

use crate::platform::{Button, Platform};
use crate::sync::computer_name;
use flate2::read::ZlibDecoder;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

const MAGIC: &[u8; 4] = b"RBRM";
const VERSION: u8 = 1;
const TCP_PORT: u16 = 47700;
const DISCOVERY_PORT: u16 = 47701;

// Téléphone → PC
const SESSION: u8 = 0x01;
const VIDEO: u8 = 0x02;
const AUDIO: u8 = 0x03;
const PING: u8 = 0x04;
const END: u8 = 0x05;
// PC → téléphone
const BUTTONS: u8 = 0x81;
const KEYFRAME: u8 = 0x82;
const PONG: u8 = 0x84;
/// Ce PC accepte les couleurs complètes et l'image du jeu à sa définition d'origine.
const FULL_COLOR: u8 = 0x85;

// Drapeaux de VIDEO
const COMPLETE: u8 = 1;
const RGB24: u8 = 2;

const MAX_MESSAGE: usize = 8 << 20;
/// Son en attente : au-delà (0,3 s), la fenêtre ne le lit plus.
const MAX_SOUND: usize = 48_000 * 2 * 3 / 10;

/// Touches dans l'ordre d'EmuButton (appli Android).
const ORDER: [Button; 14] = [
    Button::Up, Button::Down, Button::Left, Button::Right, Button::A, Button::B, Button::X, Button::Y, Button::L, Button::R, Button::Start, Button::Select,
    Button::Zl, Button::Zr,
];
/// N64 : la suite de l'ordre d'EmuButton après les clics des sticks, puis les directions du stick.
const ORDER_N64: [Button; 8] = [
    Button::CUp, Button::CDown, Button::CLeft, Button::CRight, Button::LeftUp, Button::LeftDown, Button::LeftLeft, Button::LeftRight,
];

#[derive(Clone, Default, PartialEq, Debug)]
pub struct Info {
    /// Console du jeu ; `None` = toute l'interface de ReBoy mobile.
    pub platform: Option<Platform>,
    pub title: String,
    width: usize,
    height: usize,
    rate: u32,
    channels: u8,
}

impl Info {
    fn parse(p: &[u8]) -> Option<Info> {
        let u16 = |i: usize| p.get(i..i + 2).map(|b| u16::from_le_bytes([b[0], b[1]]) as usize);
        let info = Info {
            platform: match p.first()? {
                0 => Some(Platform::Gba),
                1 => Some(Platform::Gbc),
                2 => Some(Platform::Nds),
                3 => Some(Platform::N3ds),
                4 => Some(Platform::Rpgm),
                7 => Some(Platform::N64),
                _ => None,
            },
            width: u16(1)?,
            height: u16(3)?,
            rate: u32::from_le_bytes(p.get(5..9)?.try_into().ok()?),
            channels: *p.get(9)?,
            title: String::from_utf8_lossy(p.get(12..12 + u16(10)?)?).chars().filter(|c| !c.is_control()).take(100).collect(),
        };
        let ok = (1..=2048).contains(&info.width) && (1..=2048).contains(&info.height) && (8_000..=192_000).contains(&info.rate) && (1..=2).contains(&info.channels);
        ok.then_some(info)
    }
}

/// Image reçue, en RGBA.
#[derive(Default)]
pub struct Picture {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

#[derive(Default)]
struct State {
    /// Numéro de la connexion en cours ; 0 = aucune.
    owner: u64,
    last_owner: u64,
    writer: Option<TcpStream>,
    info: Info,
    /// Une image au moins est arrivée.
    showing: bool,
    picture: Option<Picture>,
    sound: Vec<i16>,
    /// Aller-retour, en millisecondes.
    delay: u32,
    buttons: u32,
}

type Wake = Arc<dyn Fn() + Send + Sync>;

struct Shared {
    state: Mutex<State>,
    on: AtomicBool,
    wake: Wake,
}

fn lock(s: &Mutex<State>) -> MutexGuard<'_, State> {
    s.lock().unwrap_or_else(|e| e.into_inner())
}

pub struct Cast {
    shared: Option<Arc<Shared>>,
    wake: Wake,
    pub error: Option<String>,
}

impl Cast {
    pub fn new(wake: impl Fn() + Send + Sync + 'static) -> Cast {
        Cast { shared: None, wake: Arc::new(wake), error: None }
    }

    /// Commence ou arrête d'attendre le téléphone.
    pub fn enable(&mut self, on: bool) {
        self.error = None;
        if !on {
            if let Some(s) = self.shared.take() {
                s.on.store(false, Relaxed);
                hang_up(&mut lock(&s.state));
            }
        } else if self.shared.is_none() {
            let shared = Arc::new(Shared { state: Default::default(), on: AtomicBool::new(true), wake: self.wake.clone() });
            match listen(&shared) {
                Ok(()) => self.shared = Some(shared),
                Err(e) => {
                    shared.on.store(false, Relaxed);
                    self.error = Some(match e.kind() {
                        io::ErrorKind::AddrInUse => "L'ancien logiciel ReBoy Remote est ouvert : ferme-le, puis réactive cette option.".into(),
                        _ => format!("Réception impossible : {e}"),
                    });
                }
            }
        }
    }

    fn state(&self) -> Option<MutexGuard<'_, State>> {
        self.shared.as_ref().map(|s| lock(&s.state))
    }

    /// Ce que le téléphone affiche ici, dès sa première image.
    pub fn info(&self) -> Option<Info> {
        self.state().filter(|s| s.showing).map(|s| s.info.clone())
    }

    pub fn delay(&self) -> u32 {
        self.state().map_or(0, |s| s.delay)
    }

    /// Nouvelle image, s'il y en a une.
    pub fn picture(&self) -> Option<Picture> {
        self.state()?.picture.take()
    }

    /// Son arrivé depuis la dernière fois, stéréo entrelacé, et sa fréquence.
    pub fn sound(&self) -> Option<(Vec<i16>, f64)> {
        let mut s = self.state()?;
        let data = std::mem::take(&mut s.sound);
        Some((data, s.info.rate as f64))
    }

    /// `mask` : boutons enfoncés, en bits libretro.
    pub fn set_buttons(&self, mask: u32) {
        let bits = |order: &[Button]| order.iter().enumerate().filter(|(_, b)| mask & b.bit() != 0).fold(0u32, |m, (i, _)| m | 1 << i);
        let bits = bits(&ORDER) | bits(&ORDER_N64) << 16;
        if let Some(mut s) = self.state().filter(|s| s.buttons != bits) {
            // Seule la N64 a besoin des quatre octets
            let n = if s.info.platform == Some(Platform::N64) { 4 } else { 2 };
            s.buttons = bits;
            send(&mut s, BUTTONS, &bits.to_le_bytes()[..n]);
        }
    }

    /// Le joueur ne veut plus de cette diffusion : l'interface revient sur le téléphone.
    pub fn stop(&self) {
        if let Some(mut s) = self.state() {
            hang_up(&mut s);
        }
    }
}

impl Drop for Cast {
    fn drop(&mut self) {
        self.enable(false);
    }
}

fn hang_up(s: &mut State) {
    if let Some(w) = &s.writer {
        let _ = w.shutdown(Shutdown::Both);
    }
    *s = State { last_owner: s.last_owner, ..Default::default() };
}

fn send(s: &mut State, kind: u8, data: &[u8]) {
    if let Some(w) = &mut s.writer {
        let m = [&[kind][..], &(data.len() as u32).to_le_bytes(), data].concat();
        if w.write_all(&m).is_err() {
            let _ = w.shutdown(Shutdown::Both);
        }
    }
}

fn listen(shared: &Arc<Shared>) -> io::Result<()> {
    let tcp = TcpListener::bind(("0.0.0.0", TCP_PORT))?;
    let udp = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT))?;
    // Régulièrement réveillés, pour s'arrêter quand l'option est coupée
    tcp.set_nonblocking(true)?;
    udp.set_read_timeout(Some(Duration::from_millis(250)))?;
    let me = shared.clone();
    std::thread::spawn(move || {
        while me.on.load(Relaxed) {
            match tcp.accept() {
                Ok((s, _)) if s.set_nonblocking(false).is_ok() => accept(&me, s),
                _ => std::thread::sleep(Duration::from_millis(100)),
            }
        }
    });
    let me = shared.clone();
    std::thread::spawn(move || {
        let answer = [&b"RBRM!"[..], &TCP_PORT.to_le_bytes(), computer_name().as_bytes()].concat();
        let mut buf = [0; 64];
        while me.on.load(Relaxed) {
            if let Ok((n, from)) = udp.recv_from(&mut buf) {
                if &buf[..n] == b"RBRM?" {
                    let _ = udp.send_to(&answer, from);
                }
            }
        }
    });
    #[cfg(windows)]
    {
        let me = shared.clone();
        crate::bluetooth::listen(Box::new(move |s| {
            if me.on.load(Relaxed) {
                accept(&me, s);
            }
        }));
    }
    adb(shared);
    Ok(())
}

/// Câble USB sans réseau : si adb est installé, il relie le port du téléphone à celui du PC.
fn adb(shared: &Arc<Shared>) {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    let mut dirs: Vec<PathBuf> = std::env::var_os("PATH").map(|p| std::env::split_paths(&p).collect()).unwrap_or_default();
    dirs.extend(["ANDROID_HOME", "ANDROID_SDK_ROOT"].iter().filter_map(std::env::var_os).map(|d| PathBuf::from(d).join("platform-tools")));
    dirs.extend(std::env::var_os("LOCALAPPDATA").map(|d| PathBuf::from(d).join("Android/Sdk/platform-tools")));
    let Some(adb) = dirs.into_iter().filter(|d| d.is_absolute()).map(|d| d.join(exe)).find(|f| f.is_file()) else { return };
    let me = shared.clone();
    std::thread::spawn(move || {
        while me.on.load(Relaxed) {
            let port = format!("tcp:{TCP_PORT}");
            let mut c = std::process::Command::new(&adb);
            c.args(["reverse", &port, &port]).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                c.creation_flags(0x0800_0000); // sans fenêtre noire
            }
            let _ = c.status();
            std::thread::sleep(Duration::from_secs(3));
        }
    });
}

/// Le dernier téléphone arrivé prend la place du précédent.
fn accept(shared: &Arc<Shared>, stream: TcpStream) {
    let me = shared.clone();
    std::thread::spawn(move || {
        let mut id = 0;
        if let Err(e) = serve(&me, stream, &mut id) {
            eprintln!("Diffusion du téléphone : {e}");
        }
        let mut s = lock(&me.state);
        if id != 0 && s.owner == id {
            hang_up(&mut s);
        }
        drop(s);
        (me.wake)();
    });
}

fn bad(what: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, what)
}

fn serve(me: &Shared, mut stream: TcpStream, id: &mut u64) -> io::Result<()> {
    let _ = stream.set_nodelay(true);
    stream.set_read_timeout(Some(Duration::from_secs(5)))?;
    // Un téléphone qui ne lit plus ne doit pas bloquer la fenêtre
    stream.set_write_timeout(Some(Duration::from_secs(1)))?;
    let mut hello = [0; 5];
    stream.read_exact(&mut hello)?;
    if hello[..4] != MAGIC[..] || hello[4] != VERSION {
        return Err(bad("en-tête"));
    }
    let name = computer_name();
    let name = &name.as_bytes()[..name.len().min(255)];
    stream.write_all(&[&MAGIC[..], &[VERSION, name.len() as u8], name].concat())?;
    // Le téléphone donne signe de vie deux fois par seconde
    stream.set_read_timeout(Some(Duration::from_secs(10)))?;
    {
        let mut s = lock(&me.state);
        if !me.on.load(Relaxed) {
            return Ok(());
        }
        hang_up(&mut s);
        s.last_owner += 1;
        s.owner = s.last_owner;
        *id = s.owner;
        s.writer = Some(stream.try_clone()?);
        send(&mut s, FULL_COLOR, &[]);
    }

    let mut decoder = Decoder::default();
    loop {
        let mut head = [0; 5];
        stream.read_exact(&mut head)?;
        let len = u32::from_le_bytes([head[1], head[2], head[3], head[4]]) as usize;
        if len > MAX_MESSAGE {
            return Err(bad("taille"));
        }
        let mut data = Vec::new();
        (&mut stream).take(len as u64).read_to_end(&mut data)?;
        if data.len() != len {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        // Décodée avant de prendre le verrou : la fenêtre n'attend pas
        let picture = (head[0] == VIDEO).then(|| decoder.decode(&data));
        let mut s = lock(&me.state);
        if s.owner != *id {
            return Ok(());
        }
        match head[0] {
            SESSION => {
                let info = Info::parse(&data).ok_or_else(|| bad("session"))?;
                decoder = Decoder { width: info.width, height: info.height, ..Default::default() };
                if (s.info.rate, s.info.channels) != (info.rate, info.channels) {
                    s.sound.clear();
                }
                s.info = info;
            }
            VIDEO => match picture.flatten() {
                Some(p) => {
                    s.picture = Some(p);
                    s.showing = true;
                    drop(s);
                    (me.wake)();
                }
                None => send(&mut s, KEYFRAME, &[]),
            },
            AUDIO => {
                if s.sound.len() > MAX_SOUND {
                    s.sound.clear();
                }
                let samples = data.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]]));
                if s.info.channels == 1 {
                    s.sound.extend(samples.flat_map(|v| [v, v]));
                } else {
                    s.sound.extend(samples);
                }
            }
            PING => {
                if let Some(b) = data.get(8..12) {
                    s.delay = u32::from_le_bytes([b[0], b[1], b[2], b[3]]) / 1000;
                }
                send(&mut s, PONG, &data[..data.len().min(8)]);
            }
            END => return Ok(()),
            _ => {} // version future
        }
    }
}

#[derive(Default)]
struct Decoder {
    width: usize,
    height: usize,
    last: Vec<u8>,
}

impl Decoder {
    /// `None` : image abîmée, ou la première a été manquée.
    fn decode(&mut self, m: &[u8]) -> Option<Picture> {
        let (flags, z) = (*m.first()?, m.get(5..)?);
        let depth = if flags & RGB24 != 0 { 3 } else { 2 };
        let size = self.width * self.height * depth;
        let mut raw = Vec::with_capacity(size);
        let read = ZlibDecoder::new(z).take(size as u64 + 1).read_to_end(&mut raw);
        let ok = size > 0 && read.is_ok() && raw.len() == size && (flags & COMPLETE != 0 || self.last.len() == size);
        if !ok {
            self.last.clear();
            return None;
        }
        if flags & COMPLETE == 0 {
            raw.iter_mut().zip(&self.last).for_each(|(a, b)| *a ^= b);
        }
        self.last = raw;
        let mut pixels = Vec::with_capacity(self.width * self.height * 4);
        for p in self.last.chunks_exact(depth) {
            pixels.extend(match *p {
                [a, b] => {
                    let v = u16::from_le_bytes([a, b]);
                    let (r, g, b) = ((v >> 11) as u8, (v >> 5 & 63) as u8, (v & 31) as u8);
                    [r << 3 | r >> 2, g << 2 | g >> 4, b << 3 | b >> 2, 255]
                }
                [r, g, b] => [r, g, b, 255],
                _ => unreachable!(),
            });
        }
        Some(Picture { width: self.width as u32, height: self.height as u32, pixels })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::{write::ZlibEncoder, Compression};

    fn video(flags: u8, data: &[u8]) -> Vec<u8> {
        let mut z = ZlibEncoder::new(vec![flags, 0, 0, 0, 0], Compression::fast());
        z.write_all(data).unwrap();
        z.finish().unwrap()
    }

    #[test]
    fn decodes_both_color_formats() {
        let mut d = Decoder { width: 2, height: 1, ..Default::default() };
        assert!(d.decode(&video(0, &[0; 4])).is_none()); // la première image manque
        assert_eq!(d.decode(&video(COMPLETE, &[0, 0xF8, 0x1F, 0])).unwrap().pixels, [255, 0, 0, 255, 0, 0, 255, 255]);
        assert_eq!(d.decode(&video(0, &[0, 0xF8, 0, 0])).unwrap().pixels, [0, 0, 0, 255, 0, 0, 255, 255]);
        assert_eq!(d.decode(&video(COMPLETE | RGB24, &[1, 2, 3, 4, 5, 6])).unwrap().pixels, [1, 2, 3, 255, 4, 5, 6, 255]);
        // Plus de données que l'image n'en contient : refusé sans tout décompresser
        assert!(d.decode(&video(COMPLETE, &[0; 100_000])).is_none());
        assert!(d.decode(&[1, 2]).is_none());
    }

    #[test]
    fn rejects_strange_sessions() {
        let session = |w: u16, rate: u32, title: u16| [&[2u8][..], &w.to_le_bytes(), &192u16.to_le_bytes(), &rate.to_le_bytes(), &[2], &title.to_le_bytes(), b"Zelda"].concat();
        let i = Info::parse(&session(256, 48_000, 5)).unwrap();
        assert_eq!((i.platform, i.title.as_str(), i.width, i.height), (Some(Platform::Nds), "Zelda", 256, 192));
        assert!(Info::parse(&session(0, 48_000, 5)).is_none());
        assert!(Info::parse(&session(256, 0, 5)).is_none());
        assert!(Info::parse(&session(256, 48_000, 500)).is_none());
        assert!(Info::parse(&[]).is_none());
    }
}
