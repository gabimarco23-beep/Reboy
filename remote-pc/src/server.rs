//! Réception des connexions du téléphone (Wi-Fi, câble USB, Bluetooth) et décodage du flux.

use crate::audio::AudioSink;
use crate::protocol::*;
use flate2::read::ZlibDecoder;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Comment le téléphone est relié au PC.
#[derive(Clone, Copy, Debug, PartialEq)]
#[allow(dead_code)] // Bluetooth : Windows uniquement
pub enum Transport {
    Network,
    UsbAdb,
    Bluetooth,
}

impl Transport {
    pub fn label(self) -> &'static str {
        match self {
            Transport::Network => "Wi-Fi / câble",
            Transport::UsbAdb => "câble USB",
            Transport::Bluetooth => "Bluetooth",
        }
    }
}

/// Dernière image reçue, prête à afficher (0RGB).
#[derive(Default)]
pub struct Frame {
    pub width: usize,
    pub height: usize,
    pub pixels: Vec<u32>,
    pub serial: u64,
}

#[derive(Clone)]
pub struct Connected {
    pub id: u64,
    pub transport: Transport,
    pub peer: String,
    pub session: Option<SessionInfo>,
    /// Aller-retour mesuré par le téléphone, en microsecondes.
    pub rtt_us: u32,
    pub fps: u32,
}

#[derive(Default)]
pub struct Status {
    pub connected: Option<Connected>,
    pub last_error: Option<String>,
    pub adb: Option<bool>,
    pub bluetooth: Option<Result<(), String>>,
}

pub struct Shared {
    pub pc_name: String,
    pub frame: Mutex<Frame>,
    pub status: Mutex<Status>,
    pub audio: AudioSink,
    writer: Mutex<Option<(u64, TcpStream)>>,
    next_id: AtomicU64,
    pub quit: AtomicBool,
}

impl Shared {
    pub fn new(pc_name: String, audio: AudioSink) -> Arc<Shared> {
        Arc::new(Shared {
            pc_name,
            frame: Mutex::new(Frame::default()),
            status: Mutex::new(Status::default()),
            audio,
            writer: Mutex::new(None),
            next_id: AtomicU64::new(1),
            quit: AtomicBool::new(false),
        })
    }

    /// Envoie au téléphone les touches du clavier du PC.
    pub fn send_buttons(&self, mask: u16) {
        self.send(MSG_BUTTONS, &mask.to_le_bytes());
    }

    fn send(&self, kind: u8, payload: &[u8]) {
        let mut w = self.writer.lock().unwrap();
        if let Some((_, s)) = w.as_mut() {
            if write_message(s, kind, payload).is_err() {
                let _ = s.shutdown(Shutdown::Both);
            }
        }
    }

    /// Une nouvelle connexion remplace la précédente (un seul téléphone à la fois).
    pub fn accept(self: &Arc<Self>, stream: TcpStream, transport: Transport, peer: String) {
        let shared = self.clone();
        std::thread::Builder::new()
            .name("reboy-session".into())
            .spawn(move || {
                let id = shared.next_id.fetch_add(1, Ordering::Relaxed);
                let result = shared.run_session(id, stream, transport, peer);
                let mut status = shared.status.lock().unwrap();
                if status.connected.as_ref().map(|c| c.id) == Some(id) {
                    status.connected = None;
                    *shared.writer.lock().unwrap() = None;
                    shared.audio.clear();
                    shared.frame.lock().unwrap().width = 0;
                    if let Err(e) = result {
                        if e.kind() != io::ErrorKind::UnexpectedEof && e.kind() != io::ErrorKind::ConnectionReset {
                            status.last_error = Some(e.to_string());
                        }
                    }
                }
            })
            .ok();
    }

    fn run_session(&self, id: u64, mut stream: TcpStream, transport: Transport, peer: String) -> io::Result<()> {
        let _ = stream.set_nodelay(true);
        stream.set_read_timeout(Some(Duration::from_secs(5)))?;
        server_handshake(&mut stream, &self.pc_name)?;
        // Plus de délai d'attente une fois connecté : le menu du téléphone peut rester ouvert longtemps
        // (les « ping » arrivent toutes les 500 ms ; 10 s sans rien = connexion perdue).
        stream.set_read_timeout(Some(Duration::from_secs(10)))?;

        let writer = stream.try_clone()?;
        if let Some((_, old)) = self.writer.lock().unwrap().replace((id, writer)) {
            let _ = old.shutdown(Shutdown::Both);
        }
        {
            let mut status = self.status.lock().unwrap();
            status.connected = Some(Connected { id, transport, peer, session: None, rtt_us: 0, fps: 0 });
            status.last_error = None;
        }

        let mut session: Option<SessionInfo> = None;
        let mut prev: Vec<u8> = Vec::new();
        let mut raw: Vec<u8> = Vec::new();
        let mut frames = 0u32;
        let mut second = Instant::now();
        loop {
            let msg = read_message(&mut stream)?;
            match msg.kind {
                MSG_SESSION => {
                    let info = SessionInfo::parse(&msg.payload)
                        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "session invalide"))?;
                    prev.clear();
                    self.audio.clear();
                    self.update(id, |c| c.session = Some(info.clone()));
                    session = Some(info);
                }
                MSG_VIDEO => {
                    let Some(info) = session.as_ref() else { continue };
                    if msg.payload.len() < 5 {
                        continue;
                    }
                    let key = msg.payload[0] & VIDEO_KEYFRAME != 0;
                    let size = info.width * info.height * 2;
                    raw.clear();
                    let ok = ZlibDecoder::new(&msg.payload[5..]).read_to_end(&mut raw).is_ok() && raw.len() == size;
                    if !ok || (!key && prev.len() != size) {
                        // Image abîmée ou première image manquée : on redemande une image complète.
                        prev.clear();
                        self.send(MSG_KEYFRAME, &[]);
                        continue;
                    }
                    if key {
                        prev.clone_from(&raw);
                    } else {
                        for (p, d) in prev.iter_mut().zip(&raw) {
                            *p ^= d;
                        }
                    }
                    let mut frame = self.frame.lock().unwrap();
                    frame.width = info.width;
                    frame.height = info.height;
                    frame.pixels.resize(info.width * info.height, 0);
                    for (dst, px) in frame.pixels.iter_mut().zip(prev.chunks_exact(2)) {
                        *dst = rgb565_to_rgb(u16::from_le_bytes([px[0], px[1]]));
                    }
                    frame.serial += 1;
                    drop(frame);
                    frames += 1;
                    if second.elapsed() >= Duration::from_secs(1) {
                        let fps = frames;
                        self.update(id, |c| c.fps = fps);
                        frames = 0;
                        second = Instant::now();
                    }
                }
                MSG_AUDIO => {
                    if let Some(info) = session.as_ref() {
                        let samples: Vec<i16> = msg.payload.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
                        self.audio.push(&samples, info.audio_rate, info.audio_channels);
                    }
                }
                MSG_PING => {
                    if msg.payload.len() >= 12 {
                        let rtt = u32::from_le_bytes([msg.payload[8], msg.payload[9], msg.payload[10], msg.payload[11]]);
                        self.update(id, |c| c.rtt_us = rtt);
                    }
                    self.send(MSG_PONG, &msg.payload[..msg.payload.len().min(8)]);
                }
                MSG_END => {
                    session = None;
                    prev.clear();
                    self.audio.clear();
                    self.frame.lock().unwrap().width = 0;
                    self.update(id, |c| {
                        c.session = None;
                        c.fps = 0;
                    });
                }
                _ => {} // messages inconnus (version future) : ignorés
            }
        }
    }

    fn update(&self, id: u64, f: impl FnOnce(&mut Connected)) {
        let mut status = self.status.lock().unwrap();
        if let Some(c) = status.connected.as_mut().filter(|c| c.id == id) {
            f(c);
        }
    }
}

pub fn rgb565_to_rgb(p: u16) -> u32 {
    let r = ((p >> 11) & 0x1f) as u32;
    let g = ((p >> 5) & 0x3f) as u32;
    let b = (p & 0x1f) as u32;
    ((r << 3 | r >> 2) << 16) | ((g << 2 | g >> 4) << 8) | (b << 3 | b >> 2)
}

/// Écoute TCP (Wi-Fi, partage de connexion USB, adb reverse).
pub fn start_tcp(shared: Arc<Shared>) -> io::Result<()> {
    let listener = TcpListener::bind(("0.0.0.0", TCP_PORT))?;
    std::thread::Builder::new().name("reboy-tcp".into()).spawn(move || {
        for stream in listener.incoming().flatten() {
            let peer = stream.peer_addr().map(|a| a.ip());
            // Connexion venant de la machine elle-même = téléphone branché en USB via adb reverse
            let transport = match peer {
                Ok(ip) if ip.is_loopback() => Transport::UsbAdb,
                _ => Transport::Network,
            };
            let label = peer.map(|ip| ip.to_string()).unwrap_or_default();
            shared.accept(stream, transport, label);
        }
    })?;
    Ok(())
}

/// Répond aux téléphones qui cherchent un PC sur le réseau local.
pub fn start_discovery(shared: Arc<Shared>) -> io::Result<()> {
    let socket = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT))?;
    std::thread::Builder::new().name("reboy-discovery".into()).spawn(move || {
        let mut buf = [0u8; 64];
        loop {
            let Ok((n, from)) = socket.recv_from(&mut buf) else { continue };
            if &buf[..n] != DISCOVERY_ASK {
                continue;
            }
            let mut answer = DISCOVERY_ANSWER.to_vec();
            answer.extend_from_slice(&TCP_PORT.to_le_bytes());
            answer.extend_from_slice(shared.pc_name.as_bytes());
            let _ = socket.send_to(&answer, from);
        }
    })?;
    Ok(())
}

/// Câble USB sans réseau : si adb est installé, « adb reverse » relie le port du téléphone à celui du PC.
pub fn start_adb_helper(shared: Arc<Shared>) {
    let Some(adb) = find_adb() else {
        shared.status.lock().unwrap().adb = None;
        return;
    };
    let _ = std::thread::Builder::new().name("reboy-adb".into()).spawn(move || loop {
        let port = format!("tcp:{TCP_PORT}");
        let mut cmd = std::process::Command::new(&adb);
        cmd.args(["reverse", &port, &port]).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW : pas de fenêtre noire qui clignote
        }
        let ok = cmd.status().map(|s| s.success()).unwrap_or(false);
        shared.status.lock().unwrap().adb = Some(ok);
        std::thread::sleep(Duration::from_secs(3));
    });
}

fn find_adb() -> Option<std::path::PathBuf> {
    let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
    let mut candidates: Vec<std::path::PathBuf> = Vec::new();
    // À côté de ReBoy Remote (platform-tools copié dans le même dossier)
    if let Ok(me) = std::env::current_exe() {
        if let Some(dir) = me.parent() {
            candidates.push(dir.join(exe));
            candidates.push(dir.join("platform-tools").join(exe));
        }
    }
    if let Some(path) = std::env::var_os("PATH") {
        candidates.extend(std::env::split_paths(&path).map(|p| p.join(exe)));
    }
    for var in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Some(v) = std::env::var_os(var) {
            candidates.push(std::path::PathBuf::from(v).join("platform-tools").join(exe));
        }
    }
    if let Some(v) = std::env::var_os("LOCALAPPDATA") {
        candidates.push(std::path::PathBuf::from(v).join("Android/Sdk/platform-tools").join(exe));
    }
    if let Some(v) = std::env::var_os("HOME") {
        candidates.push(std::path::PathBuf::from(v).join("Android/Sdk/platform-tools").join(exe));
    }
    candidates.into_iter().find(|p| p.is_file())
}

/// Petit utilitaire pour les tests et le simulateur : écrit l'accueil côté téléphone.
#[allow(dead_code)]
pub fn client_handshake(stream: &mut (impl Read + Write)) -> io::Result<String> {
    stream.write_all(MAGIC)?;
    stream.write_all(&[VERSION])?;
    let mut head = [0u8; 6];
    stream.read_exact(&mut head)?;
    let mut name = vec![0u8; head[5] as usize];
    stream.read_exact(&mut name)?;
    Ok(String::from_utf8_lossy(&name).into_owned())
}
