//! Sauvegardes partagées avec le téléphone, par le réseau local. Voir docs/sync-protocol.md.
//!
//! Le téléphone mène l'échange : il compare les deux listes de sauvegardes et décide quoi copier.
//! Le PC répond, et refuse tout ce qui pourrait perdre une partie : remplacer la sauvegarde d'un jeu
//! ouvert, ou une sauvegarde qui a changé depuis que le téléphone l'a comparée.

use crate::rpgsave;
use crate::saves::{safe_file_name, write_atomic};
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::agreement::{agree_ephemeral, EphemeralPrivateKey, UnparsedPublicKey, ECDH_P256};
use ring::rand::{SecureRandom, SystemRandom};
use ring::{digest, hmac};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::io::{self, Read, Write};
use std::net::{TcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

pub const PORT: u16 = 47702;
const MAGIC: &[u8; 4] = b"RBS1";
const ASK: &[u8] = b"RBSY?";
const ANSWER: &[u8] = b"RBSY!";
const CONSOLES: [&str; 4] = ["gba", "gbc", "nds", "n64"];
/// Un jeu RPG Maker est un dossier, partagé comme un seul fichier « rpgm/Jeu - Profil.sav ». Voir [`rpgsave`].
const RPGM: &str = "rpgm";
/// Même limite que l'appli Android : au-delà, ce n'est pas une sauvegarde.
const MAX_SAVE: usize = 16 * 1024 * 1024;
const MAX_FRAME: usize = MAX_SAVE + 64 * 1024;
const PAIRING_TIME: Duration = Duration::from_secs(300);
const PAIRING_TRIES: u32 = 5;
const MAX_CONNECTIONS: usize = 8;

const OK: u8 = 0;
const NOT_PAIRING: u8 = 1;
const WRONG_CODE: u8 = 2;
const UNKNOWN_DEVICE: u8 = 3;

type Id = [u8; 16];
type Key = [u8; 32];

#[derive(Clone, Serialize, Deserialize)]
struct Device {
    id: String,
    name: String,
    key: String,
}

/// `<dossier ReBoy>/sync.json` : l'identité de ce PC et les téléphones associés.
#[derive(Clone, Serialize, Deserialize)]
struct Store {
    id: String,
    devices: Vec<Device>,
}

struct Pairing {
    code: String,
    until: Instant,
    tries: u32,
}

struct State {
    store: Store,
    pairing: Option<Pairing>,
    events: Vec<Event>,
    listening: bool,
    error: Option<String>,
    /// Dernier passage de chaque téléphone depuis le lancement de ReBoy.
    seen: std::collections::HashMap<String, Instant>,
}

pub enum Event {
    Paired(String),
    Received { game: String, from: String },
}

pub struct Phone {
    pub id: String,
    pub name: String,
    pub seen: Option<Duration>,
}

struct Inner {
    root: PathBuf,
    state: Mutex<State>,
    /// Sauvegarde du jeu ouvert (« gba/Jeu - Profil.sav »). Gardé verrouillé pendant chaque écriture.
    running: Mutex<Option<String>>,
    pad: crate::pad::Hub,
    connections: AtomicUsize,
    wake: Box<dyn Fn() + Send + Sync>,
}

#[derive(Clone)]
pub struct SaveSync(Arc<Inner>);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl SaveSync {
    /// `wake` est appelé quand l'interface a quelque chose de nouveau à montrer.
    pub fn new(root: &Path, wake: impl Fn() + Send + Sync + 'static) -> SaveSync {
        let path = root.join("sync.json");
        let store = std::fs::read_to_string(&path).ok().and_then(|t| match serde_json::from_str::<Store>(&t) {
            Ok(s) if unhex::<16>(&s.id).is_some() => Some(s),
            _ => {
                let _ = std::fs::rename(&path, root.join("sync.json.bad"));
                None
            }
        });
        let store = store.unwrap_or_else(|| Store { id: hex(&random::<16>()), devices: vec![] });
        let sync = SaveSync(Arc::new(Inner {
            root: root.to_path_buf(),
            state: Mutex::new(State { store, pairing: None, events: vec![], listening: false, error: None, seen: Default::default() }),
            running: Mutex::new(None),
            pad: Default::default(),
            connections: AtomicUsize::new(0),
            wake: Box::new(wake),
        }));
        // Sans téléphone associé, rien n'écoute le réseau (et le pare-feu de Windows ne demande rien).
        if !lock(&sync.0.state).store.devices.is_empty() {
            sync.listen();
        }
        sync
    }

    fn listen(&self) {
        let mut st = lock(&self.0.state);
        if st.listening {
            return;
        }
        let sockets = TcpListener::bind(("0.0.0.0", PORT)).and_then(|t| Ok((t, UdpSocket::bind(("0.0.0.0", PORT))?)));
        match sockets {
            Ok((tcp, udp)) => {
                st.listening = true;
                st.error = None;
                let (a, b) = (self.0.clone(), self.0.clone());
                std::thread::spawn(move || a.answer_discovery(udp));
                std::thread::spawn(move || b.accept(tcp));
            }
            Err(e) => st.error = Some(format!("Le port {PORT} est déjà pris. Ferme l'autre fenêtre de ReBoy, puis réessaie. ({e})")),
        }
    }

    /// Le téléphone quand il sert de manette.
    pub fn pad(&self) -> &crate::pad::Hub {
        &self.0.pad
    }

    /// Ouvre l'association : le code est à taper sur le téléphone.
    pub fn start_pairing(&self) {
        let n = u32::from_le_bytes(random()) % 1_000_000;
        self.pair_with(format!("{n:06}"));
    }

    pub fn pair_with(&self, code: String) {
        self.listen();
        let mut st = lock(&self.0.state);
        if st.listening {
            st.pairing = Some(Pairing { code, until: Instant::now() + PAIRING_TIME, tries: PAIRING_TRIES });
        }
    }

    pub fn stop_pairing(&self) {
        lock(&self.0.state).pairing = None;
    }

    /// Code en cours et temps restant.
    pub fn pairing(&self) -> Option<(String, Duration)> {
        let mut st = lock(&self.0.state);
        st.pairing.take_if(|p| p.until <= Instant::now());
        st.pairing.as_ref().map(|p| (p.code.clone(), p.until - Instant::now()))
    }

    pub fn error(&self) -> Option<String> {
        lock(&self.0.state).error.clone()
    }

    pub fn phones(&self) -> Vec<Phone> {
        let st = lock(&self.0.state);
        st.store.devices.iter().map(|d| Phone { id: d.id.clone(), name: d.name.clone(), seen: st.seen.get(&d.id).map(|t| t.elapsed()) }).collect()
    }

    pub fn forget(&self, id: &str) {
        let mut st = lock(&self.0.state);
        st.store.devices.retain(|d| d.id != id);
        if let Err(e) = self.0.save(&st.store) {
            st.error = Some(e.to_string());
        }
    }

    /// À appeler avant de lire la sauvegarde d'un jeu qui démarre, puis avec `None` quand il est fermé.
    pub fn set_running(&self, sav: Option<&Path>) {
        let rel = sav.and_then(|p| Some(format!("{}/{}", p.parent()?.file_name()?.to_str()?, p.file_name()?.to_str()?)));
        *lock(&self.0.running) = rel;
    }

    pub fn events(&self) -> Vec<Event> {
        std::mem::take(&mut lock(&self.0.state).events)
    }
}

impl Inner {
    fn save(&self, store: &Store) -> io::Result<()> {
        write_atomic(&self.root.join("sync.json"), serde_json::to_string_pretty(store)?.as_bytes())
    }

    fn event(&self, e: Event) {
        lock(&self.state).events.push(e);
        (self.wake)();
    }

    fn answer_discovery(&self, udp: UdpSocket) {
        let id = unhex::<16>(&lock(&self.state).store.id).unwrap_or_default();
        let mut msg = ANSWER.to_vec();
        msg.extend(PORT.to_le_bytes());
        msg.extend(id);
        msg.extend(computer_name().as_bytes());
        let mut buf = [0u8; 64];
        loop {
            match udp.recv_from(&mut buf) {
                Ok((n, from)) if &buf[..n] == ASK => drop(udp.send_to(&msg, from)),
                Ok(_) => {}
                // Windows signale ici les réponses qui n'ont pas trouvé leur destinataire : sans gravité
                Err(_) => std::thread::sleep(Duration::from_millis(50)),
            }
        }
    }

    fn accept(self: Arc<Self>, tcp: TcpListener) {
        for stream in tcp.incoming() {
            let Ok(stream) = stream else {
                std::thread::sleep(Duration::from_millis(50));
                continue;
            };
            if self.connections.fetch_add(1, Ordering::SeqCst) >= MAX_CONNECTIONS {
                self.connections.fetch_sub(1, Ordering::SeqCst);
                continue;
            }
            let me = self.clone();
            std::thread::spawn(move || {
                let _ = me.serve(stream);
                me.connections.fetch_sub(1, Ordering::SeqCst);
            });
        }
    }

    fn serve(&self, mut s: TcpStream) -> io::Result<()> {
        s.set_read_timeout(Some(Duration::from_secs(15)))?;
        s.set_write_timeout(Some(Duration::from_secs(15)))?;
        s.set_nodelay(true)?;
        let head: [u8; 5] = read(&mut s)?;
        if &head[..4] != MAGIC {
            return Err(bad("en-tête"));
        }
        match head[4] {
            1 => self.pair(s),
            2 => self.session(s),
            3 => self.remote(s),
            _ => Err(bad("type")),
        }
    }

    // ---------- Association ----------

    fn pair(&self, mut s: TcpStream) -> io::Result<()> {
        let their_pub: [u8; 65] = read(&mut s)?;
        let their_id: Id = read(&mut s)?;
        let [len] = read(&mut s)?;
        let mut name = vec![0; len as usize];
        s.read_exact(&mut name)?;
        if !lock(&self.state).pairing.as_ref().is_some_and(|p| p.until > Instant::now()) {
            return s.write_all(&[NOT_PAIRING]);
        }

        let rng = SystemRandom::new();
        let private = EphemeralPrivateKey::generate(&ECDH_P256, &rng).map_err(|_| bad("clé"))?;
        let public = private.compute_public_key().map_err(|_| bad("clé"))?;
        let pc = computer_name();
        let mut answer = public.as_ref().to_vec();
        answer.extend(unhex::<16>(&lock(&self.state).store.id).unwrap_or_default());
        answer.push(pc.len() as u8);
        answer.extend(pc.as_bytes());

        let mut transcript = digest::Context::new(&digest::SHA256);
        for part in [&their_pub[..], &their_id, &[len], &name, &answer] {
            transcript.update(part);
        }
        let transcript = transcript.finish();
        let secret = agree_ephemeral(private, &UnparsedPublicKey::new(&ECDH_P256, their_pub), |x| mac(x, &[b"reboy-pair", transcript.as_ref()]))
            .map_err(|_| bad("clé du téléphone"))?;
        s.write_all(&[&[OK][..], &answer].concat())?;

        let proof: Key = read(&mut s)?;
        let code = {
            let mut st = lock(&self.state);
            // Chaque essai compte, juste ou non : au bout de cinq, il faut un nouveau code.
            let Some(p) = st.pairing.as_mut().filter(|p| p.until > Instant::now()) else {
                drop(st);
                return s.write_all(&[NOT_PAIRING]);
            };
            p.tries -= 1;
            let code = p.code.clone();
            let good = check(&secret, &[b"phone", code.as_bytes()], &proof);
            if good || p.tries == 0 {
                st.pairing = None;
            }
            good.then_some(code)
        };
        let Some(code) = code else {
            (self.wake)();
            return s.write_all(&[WRONG_CODE]);
        };
        let name = clean_name(&name);
        {
            let mut st = lock(&self.state);
            let id = hex(&their_id);
            st.store.devices.retain(|d| d.id != id);
            st.store.devices.push(Device { id, name: name.clone(), key: hex(&mac(&secret, &[b"key"])) });
            self.save(&st.store)?;
        }
        self.event(Event::Paired(name));
        s.write_all(&[&[OK][..], &mac(&secret, &[b"pc", code.as_bytes()])].concat())
    }

    // ---------- Échange ----------

    /// Reconnaît un téléphone associé et chiffre la suite. `None` : inconnu, il en est averti.
    fn open(&self, mut s: TcpStream) -> io::Result<Option<(Device, Sender, Receiver)>> {
        let id: Id = read(&mut s)?;
        let theirs: Id = read(&mut s)?;
        let id = hex(&id);
        let device = lock(&self.state).store.devices.iter().find(|d| d.id == id).cloned();
        let Some((device, key)) = device.and_then(|d| Some((d.clone(), unhex::<32>(&d.key)?))) else {
            return s.write_all(&[UNKNOWN_DEVICE]).map(|_| None);
        };
        let mine: Id = random();
        s.write_all(&[&[OK][..], &mine].concat())?;
        let tx = Sender { stream: s.try_clone()?, cipher: Cipher::new(&mac(&key, &[b"s2c", &theirs, &mine])) };
        let rx = Receiver { stream: s, cipher: Cipher::new(&mac(&key, &[b"c2s", &theirs, &mine])) };
        Ok(Some((device, tx, rx)))
    }

    fn is_paired(&self, id: &str) -> bool {
        lock(&self.state).store.devices.iter().any(|d| d.id == id)
    }

    /// Mode ReboyRemote : le téléphone devient la manette.
    fn remote(&self, s: TcpStream) -> io::Result<()> {
        let Some((device, tx, rx)) = self.open(s)? else { return Ok(()) };
        // Le téléphone donne signe de vie chaque seconde : au-delà, ses touches sont relâchées
        rx.stream.set_read_timeout(Some(Duration::from_secs(4)))?;
        self.pad.serve(&device.name, tx, rx, &*self.wake, &|| self.is_paired(&device.id))
    }

    fn session(&self, s: TcpStream) -> io::Result<()> {
        let Some((device, mut tx, mut rx)) = self.open(s)? else { return Ok(()) };
        let id = &device.id;
        loop {
            let (ask, body) = parse(rx.receive()?)?;
            // Dissocié pendant l'échange : on s'arrête là
            {
                let mut st = lock(&self.state);
                if !st.store.devices.iter().any(|d| d.id == *id) {
                    return Ok(());
                }
                st.seen.insert(id.clone(), Instant::now());
            }
            let (answer, data) = match self.handle(&ask, &body, &device.name) {
                Ok(a) => a,
                Err(e) => (json!({ "error": e }), vec![]),
            };
            let head = answer.to_string();
            tx.send(&[&(head.len() as u32).to_le_bytes()[..], head.as_bytes(), &data].concat())?;
        }
    }

    fn handle(&self, ask: &Value, body: &[u8], from: &str) -> Result<(Value, Vec<u8>), String> {
        let text = |k: &str| ask[k].as_str().unwrap_or_default();
        match text("op") {
            "list" => Ok((json!({ "files": self.list(), "rpgm": true, "n64": true, "running": lock(&self.running).clone() }), vec![])),
            "get" => {
                let path = self.save_path(text("path"))?;
                if let Some(dir) = game_dir(&path) {
                    let p = rpgsave::pack(&dir, MAX_SAVE).map_err(|e| e.to_string())?.ok_or("absent")?;
                    return Ok((json!({ "hash": sha(&p.data), "mtime": millis(p.date) }), p.data));
                }
                let data = std::fs::read(&path).map_err(|e| e.to_string())?;
                Ok((json!({ "hash": sha(&data), "mtime": mtime(&path) }), data))
            }
            "put" => {
                let rel = text("path");
                let path = self.save_path(rel)?;
                if body.is_empty() || body.len() > MAX_SAVE || sha(body) != text("hash") {
                    return Err("damaged".into());
                }
                let running = lock(&self.running);
                if running.as_deref() == Some(rel) {
                    return Err("busy".into());
                }
                let game = game_dir(&path);
                let current = match &game {
                    Some(dir) => rpgsave::pack(dir, MAX_SAVE).map_err(|e| e.to_string())?.map(|p| p.data),
                    None => match std::fs::read(&path) {
                        Ok(d) => Some(d).filter(|d| !d.is_empty()),
                        Err(e) if e.kind() == io::ErrorKind::NotFound => None,
                        Err(e) => return Err(e.to_string()),
                    },
                };
                if current.as_deref().map(sha).unwrap_or_default() != text("base") {
                    return Err("changed".into());
                }
                let date = ask["mtime"].as_u64().map(|ms| UNIX_EPOCH + Duration::from_millis(ms));
                if let Some(dir) = game {
                    let keep = Some(text("aside")).filter(|d| !d.is_empty()).map(|d| self.aside(rel, d));
                    rpgsave::unpack(&dir, body, keep.as_deref(), date).map_err(|e| e.to_string())?;
                } else {
                    if let Some(old) = current.filter(|d| !blank(d)) {
                        let keep = match text("aside") {
                            "" => path.with_extension("sav.bak"),
                            date => self.aside(rel, date),
                        };
                        write_atomic(&keep, &old).map_err(|e| e.to_string())?;
                    }
                    write_atomic(&path, body).map_err(|e| e.to_string())?;
                    if let Some(date) = date {
                        let _ = std::fs::File::options().write(true).open(&path).and_then(|f| f.set_modified(date));
                    }
                }
                drop(running);
                let game = path.file_stem().unwrap_or_default().to_string_lossy().into_owned();
                self.event(Event::Received { game, from: from.to_string() });
                Ok((json!({ "ok": true }), vec![]))
            }
            _ => Err("unknown".into()),
        }
    }

    fn list(&self) -> Vec<Value> {
        let mut out = vec![];
        for c in CONSOLES {
            let Ok(dir) = std::fs::read_dir(self.root.join("saves").join(c)) else { continue };
            for e in dir.flatten() {
                let Some(rel) = e.file_name().to_str().map(|n| format!("{c}/{n}")).filter(|r| valid(r)) else { continue };
                let path = e.path();
                if !path.is_file() || e.metadata().is_ok_and(|m| m.len() > MAX_SAVE as u64) {
                    continue;
                }
                let Ok(data) = std::fs::read(&path) else { continue };
                if !data.is_empty() {
                    out.push(json!({ "path": rel, "hash": sha(&data), "mtime": mtime(&path), "blank": blank(&data) }));
                }
            }
        }
        for e in std::fs::read_dir(self.root.join("saves").join(RPGM)).into_iter().flatten().flatten() {
            let Some(rel) = e.file_name().to_str().map(|n| format!("{RPGM}/{n}.sav")).filter(|r| valid(r)) else { continue };
            if let Ok(Some(p)) = rpgsave::pack(&e.path(), MAX_SAVE) {
                out.push(json!({ "path": rel, "hash": sha(&p.data), "mtime": millis(p.date), "blank": false }));
            }
        }
        out
    }

    fn save_path(&self, rel: &str) -> Result<PathBuf, String> {
        if !valid(rel) {
            return Err("path".into());
        }
        let (console, name) = rel.split_once('/').ok_or("path")?;
        Ok(self.root.join("saves").join(console).join(name))
    }

    /// « conflits/gba/Jeu - Profil (PC, 2026-12-22 15h04).sav », sans jamais écraser un autre fichier.
    /// Pour un jeu RPG Maker, c'est un dossier du même nom sans « .sav ».
    fn aside(&self, rel: &str, date: &str) -> PathBuf {
        let (console, name) = rel.split_once('/').unwrap_or(("", rel));
        let stem = name.trim_end_matches(".sav");
        let end = if console == RPGM { "" } else { ".sav" };
        let date: String = safe_file_name(date).chars().take(30).collect();
        let dir = self.root.join("conflits").join(console);
        (1..)
            .map(|i| dir.join(if i == 1 { format!("{stem} (PC, {date}){end}") } else { format!("{stem} (PC, {date}, {i}){end}") }))
            .find(|p| !p.exists())
            .expect("nom libre")
    }
}

/// Seuls les noms « gba/Jeu - Profil.sav » sont acceptés : aucun moyen de sortir du dossier des sauvegardes.
fn valid(rel: &str) -> bool {
    let Some((console, name)) = rel.split_once('/') else { return false };
    let Some(stem) = name.strip_suffix(".sav") else { return false };
    (CONSOLES.contains(&console) || console == RPGM)
        && !stem.is_empty()
        && !stem.starts_with('.')
        && stem.chars().count() <= 120
        && !name.chars().any(|c| c.is_control() || "\\/:*?\"<>|".contains(c))
}

/// Dossier d'un jeu RPG Maker : « saves/rpgm/Jeu - Profil » pour « saves/rpgm/Jeu - Profil.sav ».
fn game_dir(sav: &Path) -> Option<PathBuf> {
    (sav.parent()?.file_name()? == RPGM).then(|| sav.with_extension(""))
}

/// Cartouche encore vierge (que des 0 ou que des FF) : elle ne remplace jamais une vraie sauvegarde.
fn blank(d: &[u8]) -> bool {
    d.first().is_none_or(|f| (*f == 0 || *f == 0xFF) && d.iter().all(|b| b == f))
}

struct Cipher {
    key: LessSafeKey,
    count: u64,
}

impl Cipher {
    fn new(key: &Key) -> Cipher {
        Cipher { key: LessSafeKey::new(UnboundKey::new(&AES_256_GCM, key).expect("clé AES")), count: 0 }
    }

    /// Un numéro par message : rien ne peut être rejoué ni déplacé.
    fn nonce(&mut self) -> Nonce {
        let mut n = [0u8; 12];
        n[..8].copy_from_slice(&self.count.to_le_bytes());
        self.count += 1;
        Nonce::assume_unique_for_key(n)
    }
}

pub(crate) struct Sender {
    stream: TcpStream,
    cipher: Cipher,
}

impl Sender {
    pub fn send(&mut self, message: &[u8]) -> io::Result<()> {
        let mut data = message.to_vec();
        let nonce = self.cipher.nonce();
        self.cipher.key.seal_in_place_append_tag(nonce, Aad::empty(), &mut data).map_err(|_| bad("chiffrement"))?;
        data.splice(..0, (data.len() as u32).to_le_bytes());
        self.stream.write_all(&data)
    }
}

pub(crate) struct Receiver {
    stream: TcpStream,
    cipher: Cipher,
}

impl Receiver {
    pub fn receive(&mut self) -> io::Result<Vec<u8>> {
        let len = u32::from_le_bytes(read(&mut self.stream)?) as usize;
        if len > MAX_FRAME {
            return Err(bad("taille"));
        }
        // La mémoire grandit avec ce qui arrive vraiment, pas avec la taille annoncée
        let mut data = Vec::new();
        (&mut self.stream).take(len as u64).read_to_end(&mut data)?;
        if data.len() != len {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        let nonce = self.cipher.nonce();
        let n = self.cipher.key.open_in_place(nonce, Aad::empty(), &mut data).map_err(|_| bad("message altéré"))?.len();
        data.truncate(n);
        Ok(data)
    }

    pub fn close(&self) {
        let _ = self.stream.shutdown(std::net::Shutdown::Both);
    }
}

/// Demande de synchronisation : taille du JSON, JSON, contenu.
fn parse(m: Vec<u8>) -> io::Result<(Value, Vec<u8>)> {
    let (n, rest) = m.split_first_chunk::<4>().ok_or_else(|| bad("message"))?;
    let n = u32::from_le_bytes(*n) as usize;
    if n > rest.len() {
        return Err(bad("message"));
    }
    Ok((serde_json::from_slice(&rest[..n])?, rest[n..].to_vec()))
}

fn bad(what: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, what.to_string())
}

fn read<const N: usize>(s: &mut impl Read) -> io::Result<[u8; N]> {
    let mut b = [0; N];
    s.read_exact(&mut b)?;
    Ok(b)
}

fn random<const N: usize>() -> [u8; N] {
    let mut b = [0; N];
    SystemRandom::new().fill(&mut b).expect("hasard du système");
    b
}

fn mac(key: &[u8], parts: &[&[u8]]) -> Key {
    let tag = hmac::sign(&hmac::Key::new(hmac::HMAC_SHA256, key), &parts.concat());
    tag.as_ref().try_into().expect("32 octets")
}

fn check(key: &[u8], parts: &[&[u8]], proof: &[u8]) -> bool {
    hmac::verify(&hmac::Key::new(hmac::HMAC_SHA256, key), &parts.concat(), proof).is_ok()
}

fn sha(d: &[u8]) -> String {
    hex(digest::digest(&digest::SHA256, d).as_ref())
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn unhex<const N: usize>(s: &str) -> Option<[u8; N]> {
    if s.len() != N * 2 || !s.bytes().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = [0; N];
    for (i, o) in out.iter_mut().enumerate() {
        *o = u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(out)
}

fn mtime(p: &Path) -> u64 {
    millis(p.metadata().and_then(|m| m.modified()).ok())
}

fn millis(t: Option<SystemTime>) -> u64 {
    t.and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_millis() as u64)
}

fn clean_name(b: &[u8]) -> String {
    let s: String = String::from_utf8_lossy(b).chars().filter(|c| !c.is_control()).take(40).collect();
    if s.trim().is_empty() { "Téléphone".into() } else { s.trim().into() }
}

pub(crate) fn computer_name() -> String {
    let name = std::env::var(if cfg!(windows) { "COMPUTERNAME" } else { "HOSTNAME" }).ok();
    let name = name.or_else(|| std::fs::read_to_string("/etc/hostname").ok()).unwrap_or_default();
    let name: String = name.trim().chars().take(40).collect();
    if name.is_empty() { "PC".into() } else { name }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn inner(name: &str) -> (SaveSync, PathBuf) {
        let root = std::env::temp_dir().join(format!("reboy-sync-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(root.join("saves/gba")).unwrap();
        (SaveSync::new(&root, || {}), root)
    }

    fn put(s: &SaveSync, path: &str, base: &str, aside: &str, data: &[u8]) -> Result<(), String> {
        s.0.handle(&json!({ "op": "put", "path": path, "hash": sha(data), "base": base, "aside": aside, "mtime": 1_700_000_000_000u64 }), data, "tel").map(|_| ())
    }

    #[test]
    fn only_save_names_are_accepted() {
        assert!(valid("gba/Pokémon - Émeraude - Joueur 1.sav"));
        for p in ["gba/../x.sav", "../x.sav", "gba/a/b.sav", "gba\\x.sav", "3ds/x.sav", "gba/x.sav.bak", "gba/.sav", "gba/x.exe", "gba/C:x.sav", "/x.sav", "gba/a\0.sav"] {
            assert!(!valid(p), "{p}");
        }
    }

    #[test]
    fn put_never_loses_a_save() {
        let (s, root) = inner("put");
        let (p, file) = ("gba/Jeu - Joueur 1.sav", root.join("saves/gba/Jeu - Joueur 1.sav"));
        put(&s, p, "", "", b"un").unwrap();
        assert_eq!(mtime(&file), 1_700_000_000_000);
        // Le téléphone croit qu'il n'y a rien, ou une autre version : refusé
        assert_eq!(put(&s, p, "", "", b"deux").unwrap_err(), "changed");
        assert_eq!(put(&s, p, &sha(b"zero"), "", b"deux").unwrap_err(), "changed");
        // Jeu ouvert sur le PC : refusé
        s.set_running(Some(&file));
        assert_eq!(put(&s, p, &sha(b"un"), "", b"deux").unwrap_err(), "busy");
        s.set_running(None);
        put(&s, p, &sha(b"un"), "", b"deux").unwrap();
        assert_eq!(std::fs::read(root.join("saves/gba/Jeu - Joueur 1.sav.bak")).unwrap(), b"un");
        // Conflit tranché : la version du PC est mise de côté, deux fois dans la même minute s'il le faut
        put(&s, p, &sha(b"deux"), "2026-12-22 15h04", b"trois").unwrap();
        put(&s, p, &sha(b"trois"), "2026-12-22 15h04", b"quatre").unwrap();
        assert_eq!(std::fs::read(root.join("conflits/gba/Jeu - Joueur 1 (PC, 2026-12-22 15h04).sav")).unwrap(), b"deux");
        assert_eq!(std::fs::read(root.join("conflits/gba/Jeu - Joueur 1 (PC, 2026-12-22 15h04, 2).sav")).unwrap(), b"trois");
        assert_eq!(std::fs::read(&file).unwrap(), b"quatre");
        // Contenu abîmé en route
        let r = s.0.handle(&json!({ "op": "put", "path": p, "hash": sha(b"a"), "base": sha(b"quatre") }), b"b", "tel");
        assert_eq!(r.unwrap_err(), "damaged");
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn blank_cartridges() {
        assert!(blank(&[0xFF; 32]) && blank(&[0; 32]) && blank(&[]));
        assert!(!blank(&[0xFF, 0]) && !blank(&[1; 8]));
    }

    #[test]
    fn list_shows_saves_only() {
        let (s, root) = inner("list");
        std::fs::write(root.join("saves/gba/A - B.sav"), b"x").unwrap();
        std::fs::write(root.join("saves/gba/A - B.sav.bak"), b"y").unwrap();
        std::fs::write(root.join("saves/gba/vide.sav"), b"").unwrap();
        let l = s.0.list();
        assert_eq!(l.len(), 1);
        assert_eq!(l[0]["path"], "gba/A - B.sav");
        std::fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn hex_round_trip() {
        let b: [u8; 16] = random();
        assert_eq!(unhex::<16>(&hex(&b)), Some(b));
        assert_eq!(unhex::<16>("zz"), None);
        assert_eq!(unhex::<1>("+1"), None);
    }
}
