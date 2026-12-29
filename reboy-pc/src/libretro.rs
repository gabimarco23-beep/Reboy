//! Frontal libretro : charge un moteur (.dll / .so), répond à ses questions et récupère image et son.
//!
//! libretro appelle des fonctions C sans contexte : l'état partagé est donc global, et un seul moteur
//! tourne à la fois. Aucun verrou n'est gardé pendant un appel au moteur, qui peut nous rappeler.

#![allow(clippy::missing_safety_doc)]

use std::collections::BTreeMap;
use std::ffi::{c_char, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI16, AtomicU32, Ordering::Relaxed};
use std::sync::{Arc, Mutex, MutexGuard};
use crate::platform::Button;
use std::time::{Duration, Instant};

pub type GlLoader = Arc<dyn Fn(&CStr) -> *const c_void + Send + Sync>;

// ---------- Structures C ----------

#[repr(C)]
struct SystemInfo {
    library_name: *const c_char,
    library_version: *const c_char,
    valid_extensions: *const c_char,
    need_fullpath: bool,
    block_extract: bool,
}

#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct Geometry {
    pub base_width: u32,
    pub base_height: u32,
    pub max_width: u32,
    pub max_height: u32,
    pub aspect_ratio: f32,
}

#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct Timing {
    pub fps: f64,
    pub sample_rate: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Default, Debug)]
pub struct AvInfo {
    pub geometry: Geometry,
    pub timing: Timing,
}

#[repr(C)]
struct GameInfo {
    path: *const c_char,
    data: *const c_void,
    size: usize,
    meta: *const c_char,
}

#[repr(C)]
struct Variable {
    key: *const c_char,
    value: *const c_char,
}

#[repr(C)]
struct OptionValue {
    value: *const c_char,
    label: *const c_char,
}

const VALUES_MAX: usize = 128;

#[repr(C)]
struct OptionV1 {
    key: *const c_char,
    desc: *const c_char,
    info: *const c_char,
    values: [OptionValue; VALUES_MAX],
    default: *const c_char,
}

#[repr(C)]
struct OptionV2 {
    key: *const c_char,
    desc: *const c_char,
    desc_categorized: *const c_char,
    info: *const c_char,
    info_categorized: *const c_char,
    category: *const c_char,
    values: [OptionValue; VALUES_MAX],
    default: *const c_char,
}

#[repr(C)]
struct OptionsV2 {
    categories: *const c_void,
    definitions: *const OptionV2,
}

/// `retro_core_options_intl` et `retro_core_options_v2_intl` : version anglaise, puis traduite.
#[repr(C)]
struct Intl<T> {
    us: *const T,
    local: *const T,
}

type ProcAddress = Option<unsafe extern "C" fn()>;

#[repr(C)]
#[derive(Clone, Copy)]
pub struct HwRender {
    context_type: u32,
    context_reset: Option<unsafe extern "C" fn()>,
    get_current_framebuffer: Option<unsafe extern "C" fn() -> usize>,
    get_proc_address: Option<unsafe extern "C" fn(*const c_char) -> ProcAddress>,
    pub depth: bool,
    pub stencil: bool,
    pub bottom_left_origin: bool,
    version_major: u32,
    version_minor: u32,
    cache_context: bool,
    context_destroy: Option<unsafe extern "C" fn()>,
    debug_context: bool,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct KeyboardCallback {
    callback: Option<unsafe extern "C" fn(bool, u32, u32, u16)>,
}

/// `retro_message_ext`. `retro_message` commence aussi par le texte ; le reste n'est pas lu.
#[repr(C)]
struct Message {
    msg: *const c_char,
}

const HW_OPENGL: u32 = 1;
const HW_OPENGL_CORE: u32 = 3;

// ---------- État partagé avec le moteur ----------

#[derive(Default)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
    /// RGBA, une image après l'autre ; vide si le moteur dessine lui-même en OpenGL.
    pub pixels: Vec<u8>,
    pub hardware: bool,
    /// Vrai si l'image a changé depuis le dernier affichage.
    pub fresh: bool,
}

struct CoreOption {
    values: Vec<String>,
    default: CString,
    chosen: Option<CString>,
}

#[derive(Default)]
struct Dirs {
    system: CString,
    save: CString,
}

/// Version OpenGL de la fenêtre et de quoi charger ses fonctions.
pub struct GlInfo {
    pub loader: GlLoader,
    pub version: (u32, u32),
}

static FRAME: Mutex<Frame> = Mutex::new(Frame { width: 0, height: 0, pixels: Vec::new(), hardware: false, fresh: false });
static AUDIO: Mutex<Vec<i16>> = Mutex::new(Vec::new());
static OPTIONS: Mutex<BTreeMap<String, CoreOption>> = Mutex::new(BTreeMap::new());
/// Réglages voulus, gardés car certains moteurs (melonDS DS) ne déclarent leurs options qu'en ouvrant le jeu.
static RULES: Mutex<Vec<Rule>> = Mutex::new(Vec::new());
static DIRS: Mutex<Option<Dirs>> = Mutex::new(None);
static AV: Mutex<Option<AvInfo>> = Mutex::new(None);
static HW: Mutex<Option<HwRender>> = Mutex::new(None);
static GL: Mutex<Option<GlInfo>> = Mutex::new(None);
static PIXEL_FORMAT: AtomicU32 = AtomicU32::new(0);
static OPTIONS_DIRTY: AtomicBool = AtomicBool::new(false);
static FBO: AtomicU32 = AtomicU32::new(0);
static BUTTONS: AtomicU32 = AtomicU32::new(0);
static TOUCH: AtomicBool = AtomicBool::new(false);
static TOUCH_X: AtomicI16 = AtomicI16::new(0);
static TOUCH_Y: AtomicI16 = AtomicI16::new(0);
/// Sticks gauche puis droit, x puis y (vers le bas).
static STICKS: [AtomicI16; 4] = [const { AtomicI16::new(0) }; 4];
static MUTED: AtomicBool = AtomicBool::new(false);
static KEYBOARD: Mutex<Option<KeyboardCallback>> = Mutex::new(None);
/// Touches du clavier à donner au moteur (codes RETROK), et celles qu'il croit enfoncées.
static KEYS: Mutex<(Vec<u32>, Vec<u32>)> = Mutex::new((Vec::new(), Vec::new()));
/// Texte pas encore donné à Cemu, et quand le dernier a été validé.
static TYPED: Mutex<(String, Option<Instant>)> = Mutex::new((String::new(), None));
/// Le jeu attend du texte (script assets/reboy_text_input.rb, ou clavier de la Wii U).
static TEXT_MODE: AtomicBool = AtomicBool::new(false);
/// Le jeu s'est terminé de lui-même.
static ENDED: AtomicBool = AtomicBool::new(false);
/// Première erreur du script d'un jeu RPG Maker, et si le moteur a abandonné la partie à cause d'elle.
static CRASH: Mutex<(Option<String>, bool)> = Mutex::new((None, false));
static MESSAGES: Mutex<Vec<String>> = Mutex::new(Vec::new());
/// Les messages du moteur viennent du jeu et sont à montrer (RPG Maker).
static SHOW_MESSAGES: AtomicBool = AtomicBool::new(false);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

unsafe fn text(p: *const c_char) -> String {
    if p.is_null() { String::new() } else { CStr::from_ptr(p).to_string_lossy().into_owned() }
}

fn cstring(s: &str) -> CString {
    CString::new(s.replace('\0', "")).unwrap_or_default()
}

/// À appeler une fois, quand la fenêtre OpenGL existe.
pub fn set_gl(info: GlInfo) {
    *lock(&GL) = Some(info);
}

pub fn gl_loader() -> Option<GlLoader> {
    lock(&GL).as_ref().map(|g| g.loader.clone())
}

pub fn frame() -> MutexGuard<'static, Frame> {
    lock(&FRAME)
}

pub fn set_buttons(mask: u32) {
    BUTTONS.store(mask, Relaxed);
}

/// Version OpenGL de la fenêtre.
pub fn gl_version() -> (u32, u32) {
    lock(&GL).as_ref().map_or((0, 0), |g| g.version)
}

/// Touches du clavier enfoncées (codes RETROK), pour les jeux qui le lisent directement.
pub fn set_keys(codes: Vec<u32>) {
    lock(&KEYS).0 = codes;
}

/// Texte à écrire dans un jeu Wii U : « \u{8} » efface, « \n » valide.
pub fn type_text(text: &str) {
    lock(&TYPED).0.push_str(text);
}

pub fn text_mode() -> bool {
    TEXT_MODE.load(Relaxed)
}

/// Erreur qui a arrêté le jeu : le moteur ne donne plus d'image.
pub fn crashed() -> Option<String> {
    let crash = lock(&CRASH);
    crash.1.then(|| crash.0.clone().unwrap_or_default())
}

pub fn ended() -> bool {
    ENDED.load(Relaxed)
}

pub fn take_messages() -> Vec<String> {
    std::mem::take(&mut *lock(&MESSAGES))
}

/// Position du stylet dans l'image complète, de 0 à 1.
pub fn set_touch(pos: Option<(f32, f32)>) {
    if let Some((x, y)) = pos {
        let conv = |v: f32| ((v.clamp(0.0, 1.0) * 2.0 - 1.0) * 32767.0) as i16;
        TOUCH_X.store(conv(x), Relaxed);
        TOUCH_Y.store(conv(y), Relaxed);
    }
    TOUCH.store(pos.is_some(), Relaxed);
}

pub fn set_sticks(sticks: [i16; 4]) {
    STICKS.iter().zip(sticks).for_each(|(s, v)| s.store(v, Relaxed));
}

/// La fenêtre a au moins cette version d'OpenGL (le vrai, pas OpenGL ES).
pub fn has_gl(version: (u32, u32)) -> bool {
    lock(&GL).as_ref().is_some_and(|g| g.version >= version)
}

/// Image hors écran dans laquelle le moteur dessine.
pub fn set_framebuffer(id: u32) {
    FBO.store(id, Relaxed);
}

/// Avance rapide : les images sautées ne sont pas converties.
pub fn skip_video(skip: bool) {
    MUTED.store(skip, Relaxed);
}

// ---------- Fonctions données au moteur ----------

unsafe extern "C" fn cb_video(data: *const c_void, width: u32, height: u32, pitch: usize) {
    if data.is_null() || width == 0 || height == 0 || MUTED.load(Relaxed) {
        return;
    }
    let mut f = lock(&FRAME);
    f.width = width;
    f.height = height;
    f.fresh = true;
    // RETRO_HW_FRAME_BUFFER_VALID = (void*)-1
    f.hardware = data as usize == usize::MAX;
    if f.hardware {
        return;
    }
    let (w, h) = (width as usize, height as usize);
    f.pixels.resize(w * h * 4, 255);
    let format = PIXEL_FORMAT.load(Relaxed);
    for (y, line) in f.pixels.chunks_exact_mut(w * 4).enumerate() {
        let src = (data as *const u8).add(y * pitch);
        if format == 1 {
            let src = std::slice::from_raw_parts(src, w * 4);
            for (d, s) in line.chunks_exact_mut(4).zip(src.chunks_exact(4)) {
                d.copy_from_slice(&[s[2], s[1], s[0], 255]);
            }
        } else {
            let src = std::slice::from_raw_parts(src, w * 2);
            for (d, s) in line.chunks_exact_mut(4).zip(src.chunks_exact(2)) {
                d.copy_from_slice(&rgb16(u16::from_le_bytes([s[0], s[1]]), format == 2));
            }
        }
    }
}

fn rgb16(c: u16, is_565: bool) -> [u8; 4] {
    let five = |v: u16| ((v & 31) << 3 | (v & 31) >> 2) as u8;
    if is_565 {
        let g = c >> 5 & 63;
        [five(c >> 11), (g << 2 | g >> 4) as u8, five(c), 255]
    } else {
        [five(c >> 10), five(c >> 5), five(c), 255]
    }
}

unsafe extern "C" fn cb_audio(l: i16, r: i16) {
    lock(&AUDIO).extend([l, r]);
}

unsafe extern "C" fn cb_audio_batch(data: *const i16, frames: usize) -> usize {
    if !data.is_null() {
        lock(&AUDIO).extend_from_slice(std::slice::from_raw_parts(data, frames * 2));
    }
    frames
}

unsafe extern "C" fn cb_input_poll() {}

unsafe extern "C" fn cb_input_state(port: u32, device: u32, index: u32, id: u32) -> i16 {
    if port != 0 {
        return 0;
    }
    let buttons = BUTTONS.load(Relaxed);
    match (device & 0xff, id) {
        (1, 256) => buttons as i16,
        (1, 0..=15) => (buttons >> id & 1) as i16,
        // Souris : seulement le clic, la position passe par le pointeur
        (2, 2) => TOUCH.load(Relaxed) as i16,
        (5, 0 | 1) if index < 2 => STICKS[(index * 2 + id) as usize].load(Relaxed),
        (6, _) if index > 0 => 0,
        (6, 0) => TOUCH_X.load(Relaxed),
        (6, 1) => TOUCH_Y.load(Relaxed),
        (6, 2 | 3) => TOUCH.load(Relaxed) as i16,
        _ => 0,
    }
}

/// Remplace les valeurs dans le modèle d'un message (`%s`, `%.*s`, `%d`, `%u`, `%llu`…). S'arrête à la
/// première forme inconnue ou quand il n'y a plus de valeur : la suite du modèle est gardée telle quelle.
unsafe fn format_log(model: &str, args: &[usize]) -> String {
    let mut out = String::new();
    let mut args = args.iter().copied();
    let mut rest = model;
    while let Some(at) = rest.find('%') {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        let spec = &rest[1..];
        let body = spec.trim_start_matches(['l', 'z']);
        let long = body.len() < spec.len();
        let (value, used) = if spec.starts_with('%') {
            (Some("%".into()), 2)
        } else if spec.starts_with('s') {
            (args.next().map(|p| if p == 0 { String::new() } else { text(p as *const c_char) }), 2)
        } else if spec.starts_with(".*s") {
            let value = args.next().zip(args.next()).filter(|(_, p)| *p != 0).map(|(len, p)| {
                // Longueur annoncée, sans dépasser la fin du texte
                let p = p as *const u8;
                let len = (0..len as u32 as usize).take_while(|i| *p.add(*i) != 0).count();
                String::from_utf8_lossy(std::slice::from_raw_parts(p, len)).into_owned()
            });
            (value, 4)
        } else if body.starts_with(['d', 'i', 'u']) {
            let signed = !body.starts_with('u');
            let value = args.next().map(|n| match (signed, long) {
                (true, true) => (n as i64).to_string(),
                (true, false) => (n as i32).to_string(),
                (false, true) => n.to_string(),
                (false, false) => (n as u32).to_string(),
            });
            (value, rest.len() - body.len() + 1)
        } else {
            (None, 0)
        };
        let Some(value) = value else { break };
        out.push_str(&value);
        rest = &rest[used..];
    }
    out + rest
}

/// La vraie fonction est variadique ; seules ses quatre premières valeurs sont lues. Valable avec les
/// conventions d'appel x86-64 de Windows et de Linux.
unsafe extern "C" fn cb_log(level: u32, fmt: *const c_char, a: usize, b: usize, c: usize, d: usize) {
    // Windows ne donne que les deux premières dans des registres, et Linux les quatre
    let message = format_log(&text(fmt), &[a, b, c, d]);
    if let Some((_, on)) = message.split_once("reboy:texte:") {
        TEXT_MODE.store(on.starts_with('1'), Relaxed);
        return;
    }
    if let Some((_, error)) = message.split_once("[mkxp-z exception] ") {
        lock(&CRASH).0.get_or_insert_with(|| error.trim_end().into());
    } else if message.contains("Game threw an exception; terminating") {
        lock(&CRASH).1 = true;
    }
    // Chaque lecture de fichier de mkxp-z : des dizaines de milliers de lignes, qui figent le jeu
    let file_access = level < 2 && message.contains("wasi.cpp");
    if level >= 2 || (!file_access && std::env::var_os("REBOY_DEBUG").is_some()) {
        eprintln!("[moteur] {}", message.trim_end());
    }
}

unsafe extern "C" fn cb_framebuffer() -> usize {
    FBO.load(Relaxed) as usize
}

unsafe extern "C" fn cb_proc_address(name: *const c_char) -> ProcAddress {
    let loader = lock(&GL).as_ref()?.loader.clone();
    let name = CStr::from_ptr(name);
    let p = crate::shaders::hook(name, crate::bench::watch(name, loader(name)));
    std::mem::transmute::<*const c_void, ProcAddress>(p)
}

unsafe fn declare(key: *const c_char, values: &[OptionValue], default: *const c_char) {
    let values: Vec<String> = values.iter().take_while(|v| !v.value.is_null()).map(|v| text(v.value)).collect();
    let default = if default.is_null() { values.first().cloned().unwrap_or_default() } else { text(default) };
    lock(&OPTIONS).insert(text(key), CoreOption { values, default: cstring(&default), chosen: None });
}

unsafe fn declare_v1(mut d: *const OptionV1) {
    while !d.is_null() && !(*d).key.is_null() {
        declare((*d).key, &(*d).values, (*d).default);
        d = d.add(1);
    }
}

unsafe fn declare_v2(o: *const OptionsV2) {
    if o.is_null() {
        return;
    }
    let mut d = (*o).definitions;
    while !d.is_null() && !(*d).key.is_null() {
        declare((*d).key, &(*d).values, (*d).default);
        d = d.add(1);
    }
}

/// Ancienne forme : « Description; val1|val2 », la première valeur est celle par défaut.
unsafe fn declare_v0(mut v: *const Variable) {
    while !v.is_null() && !(*v).key.is_null() {
        let t = text((*v).value);
        let list = t.split_once(';').map_or(t.as_str(), |(_, l)| l).trim_start();
        let values: Vec<String> = list.split('|').map(str::to_string).collect();
        let default = cstring(&values[0]);
        lock(&OPTIONS).insert(text((*v).key), CoreOption { values, default, chosen: None });
        v = v.add(1);
    }
}

unsafe fn accept_hw(cb: *mut HwRender) -> bool {
    let gl = lock(&GL);
    let Some(gl) = gl.as_ref() else { return false };
    let cb = &mut *cb;
    if !matches!(cb.context_type, HW_OPENGL | HW_OPENGL_CORE) || (cb.version_major, cb.version_minor) > gl.version {
        return false;
    }
    cb.get_current_framebuffer = Some(cb_framebuffer);
    cb.get_proc_address = Some(cb_proc_address);
    *lock(&HW) = Some(*cb);
    true
}

const EXPERIMENTAL: u32 = 0x10000;

/// Début du message qui montre le texte en cours.
pub const TYPING: &str = "Texte : ";

/// Messages de Cemu que le joueur peut voir. Ils disent aussi quand le jeu attend un texte.
fn in_french(m: String) -> String {
    if m.starts_with("No disc key for ") {
        return "Ce disque est chiffré et sa clé manque. Importe ton fichier keys.txt dans Paramètres > Wii U, ou mets la clé à côté du jeu, sous le même nom avec l'extension .key.".into();
    }
    if m.starts_with("Software keyboard:") {
        *lock(&TYPED) = Default::default();
        TEXT_MODE.store(true, Relaxed);
        return "Le jeu attend un texte : écris-le au clavier ou sur le téléphone, puis Entrée.".into();
    }
    match m.strip_prefix("Keyboard: ") {
        Some(t) => {
            // Entrée refusée (texte trop court) : le jeu attend toujours
            if lock(&TYPED).1.is_none_or(|t| t.elapsed() > Duration::from_millis(500)) {
                TEXT_MODE.store(true, Relaxed);
            }
            format!("{TYPING}{t}")
        }
        None => m,
    }
}

unsafe extern "C" fn cb_environment(cmd: u32, data: *mut c_void) -> bool {
    match cmd {
        3 => *(data as *mut bool) = true, // GET_CAN_DUPE
        6 | 60 if SHOW_MESSAGES.load(Relaxed) => {
            // SET_MESSAGE, SET_MESSAGE_EXT : le texte est au même endroit
            let m = in_french(text((*(data as *const Message)).msg));
            // Déjà dit en français par rpgm::prepare
            let mut messages = lock(&MESSAGES);
            if !m.is_empty() && !m.contains("run time package") && !messages.contains(&m) {
                messages.push(m);
            }
        }
        7 => ENDED.store(true, Relaxed), // SHUTDOWN
        12 => *lock(&KEYBOARD) = Some(*(data as *const KeyboardCallback)),
        9 | 31 => {
            // GET_SYSTEM_DIRECTORY, GET_SAVE_DIRECTORY : les CString vivent jusqu'au prochain chargement
            let dirs = lock(&DIRS);
            let Some(d) = dirs.as_ref() else { return false };
            *(data as *mut *const c_char) = if cmd == 9 { d.system.as_ptr() } else { d.save.as_ptr() };
        }
        10 => {
            let f = *(data as *const u32);
            if f > 2 {
                return false;
            }
            PIXEL_FORMAT.store(f, Relaxed);
        }
        14 => return accept_hw(data as *mut HwRender),
        15 => {
            // GET_VARIABLE
            let v = &mut *(data as *mut Variable);
            let options = lock(&OPTIONS);
            let Some(o) = options.get(&text(v.key)) else {
                v.value = std::ptr::null();
                return false;
            };
            v.value = o.chosen.as_ref().unwrap_or(&o.default).as_ptr();
        }
        16 => declare_v0(data as *const Variable),
        17 => *(data as *mut bool) = OPTIONS_DIRTY.swap(false, Relaxed),
        27 => *(data as *mut *const c_void) = cb_log as *const c_void,
        32 => {
            *lock(&AV) = Some(*(data as *const AvInfo));
        }
        37 => {
            if let Some(av) = lock(&AV).as_mut() {
                let g = *(data as *const Geometry);
                // SET_GEOMETRY n'a pas le droit de changer le maximum
                av.geometry = Geometry { max_width: av.geometry.max_width.max(g.max_width), max_height: av.geometry.max_height.max(g.max_height), ..g };
            }
        }
        39 => *(data as *mut u32) = 0, // GET_LANGUAGE : anglais
        52 => *(data as *mut u32) = 2, // GET_CORE_OPTIONS_VERSION
        53 => declare_v1(data as *const OptionV1),
        54 => declare_v1((*(data as *const Intl<OptionV1>)).us),
        67 => declare_v2(data as *const OptionsV2),
        68 => declare_v2((*(data as *const Intl<OptionsV2>)).us),
        56 => *(data as *mut u32) = HW_OPENGL_CORE, // GET_PREFERRED_HW_RENDER
        // Acceptés sans rien faire : niveau de performance, description des touches, mémoire, succès…
        8 | 11 | 18 | 34 | 35 | 44 | 55 | 69 => {}
        c if c == 36 | EXPERIMENTAL || c == 42 | EXPERIMENTAL || c == 44 | EXPERIMENTAL || c == 51 | EXPERIMENTAL => {}
        _ => return false,
    }
    if matches!(cmd, 16 | 53 | 54 | 67 | 68) {
        apply_rules();
    }
    true
}

// ---------- Le moteur ----------

struct Api {
    init: unsafe extern "C" fn(),
    deinit: unsafe extern "C" fn(),
    system_info: unsafe extern "C" fn(*mut SystemInfo),
    av_info: unsafe extern "C" fn(*mut AvInfo),
    set_environment: unsafe extern "C" fn(unsafe extern "C" fn(u32, *mut c_void) -> bool),
    set_video: unsafe extern "C" fn(unsafe extern "C" fn(*const c_void, u32, u32, usize)),
    set_audio: unsafe extern "C" fn(unsafe extern "C" fn(i16, i16)),
    set_audio_batch: unsafe extern "C" fn(unsafe extern "C" fn(*const i16, usize) -> usize),
    set_input_poll: unsafe extern "C" fn(unsafe extern "C" fn()),
    set_input_state: unsafe extern "C" fn(unsafe extern "C" fn(u32, u32, u32, u32) -> i16),
    reset: unsafe extern "C" fn(),
    run: unsafe extern "C" fn(),
    serialize_size: unsafe extern "C" fn() -> usize,
    serialize: unsafe extern "C" fn(*mut c_void, usize) -> bool,
    unserialize: unsafe extern "C" fn(*const c_void, usize) -> bool,
    load_game: unsafe extern "C" fn(*const GameInfo) -> bool,
    unload_game: unsafe extern "C" fn(),
    memory_data: unsafe extern "C" fn(u32) -> *mut c_void,
    memory_size: unsafe extern "C" fn(u32) -> usize,
}

impl Api {
    unsafe fn open(path: &Path) -> Result<Api, String> {
        let lib = libloading::Library::new(path).map_err(|e| format!("Moteur illisible : {e}"))?;
        // Jamais refermée : plusieurs moteurs supportent mal d'être déchargés (voir `fresh_copy`).
        let lib: &'static libloading::Library = Box::leak(Box::new(lib));
        macro_rules! sym {
            ($n:literal) => {
                *lib.get(concat!($n, "\0").as_bytes()).map_err(|_| format!("Moteur incomplet : {}", $n))?
            };
        }
        Ok(Api {
            init: sym!("retro_init"),
            deinit: sym!("retro_deinit"),
            system_info: sym!("retro_get_system_info"),
            av_info: sym!("retro_get_system_av_info"),
            set_environment: sym!("retro_set_environment"),
            set_video: sym!("retro_set_video_refresh"),
            set_audio: sym!("retro_set_audio_sample"),
            set_audio_batch: sym!("retro_set_audio_sample_batch"),
            set_input_poll: sym!("retro_set_input_poll"),
            set_input_state: sym!("retro_set_input_state"),
            reset: sym!("retro_reset"),
            run: sym!("retro_run"),
            serialize_size: sym!("retro_serialize_size"),
            serialize: sym!("retro_serialize"),
            unserialize: sym!("retro_unserialize"),
            load_game: sym!("retro_load_game"),
            unload_game: sym!("retro_unload_game"),
            memory_data: sym!("retro_get_memory_data"),
            memory_size: sym!("retro_get_memory_size"),
        })
    }
}

pub struct LoadRequest<'a> {
    pub core: &'a Path,
    pub rom: &'a Path,
    /// Nom sans extension donné au jeu : les moteurs qui écrivent eux-mêmes leur sauvegarde l'utilisent.
    pub name: &'a str,
    pub system_dir: &'a Path,
    pub save_dir: &'a Path,
    pub cache_dir: &'a Path,
    pub options: &'a [Rule],
    /// Dossier (RPG Maker) ou fichier de plusieurs Go (3DS, Wii U) : le moteur le lit sur place, et ses messages sont montrés.
    pub in_place: bool,
    /// Cemu lit les caractères tapés, et cherche lui-même son contexte OpenGL.
    pub cemu: bool,
}

pub struct Core {
    api: Api,
    pub name: String,
    hw_ready: bool,
    cemu: bool,
    // Gardés tant que le jeu tourne : certains moteurs lisent directement dedans.
    _rom: Vec<u8>,
    _path: CString,
}

/// Ouvre un moteur sans lancer de jeu, pour vérifier qu'il est utilisable.
pub fn core_version(path: &Path) -> Result<String, String> {
    unsafe {
        let api = Api::open(path)?;
        let mut info: SystemInfo = std::mem::zeroed();
        (api.system_info)(&mut info);
        Ok(format!("{} {}", text(info.library_name), text(info.library_version)))
    }
}

/// Une règle de réglage : pour chaque option dont le nom finit par `key`, prendre la première valeur
/// préférée que le moteur connaît. Marche ainsi avec les différents moteurs d'une même console.
#[derive(Clone)]
pub struct Rule {
    pub key: std::borrow::Cow<'static, str>,
    pub values: Vec<String>,
}

pub fn rule(key: &'static str, values: &[&str]) -> Rule {
    Rule { key: key.into(), values: values.iter().map(|s| s.to_string()).collect() }
}

pub fn apply_options(rules: &[Rule]) {
    *lock(&RULES) = rules.to_vec();
    apply_rules();
}

fn apply_rules() {
    let mut options = lock(&OPTIONS);
    for r in lock(&RULES).iter() {
        for (key, o) in options.iter_mut().filter(|(k, _)| k.ends_with(&*r.key)) {
            let found = r.values.iter().find_map(|want| o.values.iter().find(|v| v.eq_ignore_ascii_case(want)));
            if let Some(v) = found {
                let v = cstring(v);
                if o.chosen.as_ref().unwrap_or(&o.default) != &v {
                    if std::env::var_os("REBOY_DEBUG").is_some() {
                        eprintln!("[réglage] {key} = {v:?}");
                    }
                    o.chosen = Some(v);
                    OPTIONS_DIRTY.store(true, Relaxed);
                }
            }
        }
    }
}

/// Cemu cherche les fonctions de GLX parmi celles du programme, où la fenêtre ne les met pas : sans elles,
/// il ne trouve pas son contexte OpenGL et l'image reste noire.
#[cfg(target_os = "linux")]
fn share_gl() {
    use libloading::os::unix::{Library, RTLD_GLOBAL, RTLD_NOW};
    for name in ["libGL.so.1", "libX11.so.6"] {
        match unsafe { Library::open(Some(name), RTLD_NOW | RTLD_GLOBAL) } {
            Ok(l) => std::mem::forget(l),
            Err(e) => eprintln!("{name} : {e}"),
        }
    }
}

impl Core {
    pub fn load(req: &LoadRequest) -> Result<Core, String> {
        for d in [req.system_dir, req.save_dir, req.cache_dir] {
            std::fs::create_dir_all(d).map_err(|e| format!("{} : {e}", d.display()))?;
        }
        *lock(&FRAME) = Frame::default();
        lock(&AUDIO).clear();
        lock(&OPTIONS).clear();
        apply_options(req.options);
        *lock(&AV) = None;
        *lock(&HW) = None;
        PIXEL_FORMAT.store(0, Relaxed);
        FBO.store(0, Relaxed);
        MUTED.store(false, Relaxed);
        set_buttons(0);
        set_sticks([0; 4]);
        set_touch(None);
        *lock(&KEYBOARD) = None;
        *lock(&KEYS) = Default::default();
        *lock(&TYPED) = Default::default();
        TEXT_MODE.store(false, Relaxed);
        ENDED.store(false, Relaxed);
        *lock(&CRASH) = (None, false);
        SHOW_MESSAGES.store(req.in_place, Relaxed);
        lock(&MESSAGES).clear();
        *lock(&DIRS) = Some(Dirs { system: cstring(&req.system_dir.to_string_lossy()), save: cstring(&req.save_dir.to_string_lossy()) });

        #[cfg(target_os = "linux")]
        if req.cemu {
            share_gl();
        }
        unsafe {
            let api = Api::open(&fresh_copy(req.core, req.cache_dir))?;
            (api.set_environment)(cb_environment);
            (api.set_video)(cb_video);
            (api.set_audio)(cb_audio);
            (api.set_audio_batch)(cb_audio_batch);
            (api.set_input_poll)(cb_input_poll);
            (api.set_input_state)(cb_input_state);
            (api.init)();
            let mut info: SystemInfo = std::mem::zeroed();
            (api.system_info)(&mut info);
            let name = format!("{} {}", text(info.library_name), text(info.library_version));

            let ext = req.rom.extension().unwrap_or_default().to_string_lossy();
            let named: PathBuf = if req.in_place { req.rom.to_path_buf() } else { req.cache_dir.join(format!("{}.{ext}", req.name)) };
            let mut rom = Vec::new();
            if req.in_place {
                // Rien à copier
            } else if info.need_fullpath {
                if let Err(e) = link_rom(req.rom, &named) {
                    (api.deinit)();
                    return Err(format!("Jeu illisible : {e}"));
                }
            } else {
                match std::fs::read(req.rom) {
                    Ok(d) => rom = d,
                    Err(e) => {
                        (api.deinit)();
                        return Err(format!("Jeu illisible : {e}"));
                    }
                }
            }
            let path = cstring(&named.to_string_lossy());
            let game = GameInfo {
                path: path.as_ptr(),
                data: if rom.is_empty() { std::ptr::null() } else { rom.as_ptr().cast() },
                size: rom.len(),
                meta: std::ptr::null(),
            };
            if !(api.load_game)(&game) {
                (api.deinit)();
                let why = take_messages().join(" ");
                return Err(format!("{name} n'a pas pu ouvrir ce jeu. {why}").trim_end().to_string());
            }
            let mut av = AvInfo::default();
            (api.av_info)(&mut av);
            if av.timing.fps <= 0.0 {
                av.timing.fps = 60.0;
            }
            *lock(&AV) = Some(av);
            Ok(Core { api, name, hw_ready: false, cemu: req.cemu, _rom: rom, _path: path })
        }
    }

    pub fn av(&self) -> AvInfo {
        lock(&AV).unwrap_or_default()
    }

    /// Le moteur dessine lui-même avec la carte graphique.
    pub fn hw(&self) -> Option<HwRender> {
        *lock(&HW)
    }

    /// L'image hors écran est prête : le moteur peut créer ses objets OpenGL.
    pub fn context_reset(&mut self) {
        if let Some(HwRender { context_reset: Some(f), .. }) = self.hw() {
            unsafe { f() };
        }
        self.hw_ready = true;
    }

    /// Vrai quand `run` peut être appelé (contexte OpenGL prêt si le moteur en veut un).
    pub fn ready(&self) -> bool {
        self.hw_ready || self.hw().is_none()
    }

    pub fn run(&mut self) {
        if self.cemu {
            send_text();
        } else {
            send_keys();
        }
        // Start valide aussi le clavier de la Wii U
        if self.cemu && BUTTONS.load(Relaxed) & Button::Start.bit() != 0 && text_mode() {
            lock(&TYPED).1 = Some(Instant::now());
            TEXT_MODE.store(false, Relaxed);
        }
        unsafe { (self.api.run)() }
    }

    pub fn take_audio(&mut self) -> Vec<i16> {
        std::mem::take(&mut *lock(&AUDIO))
    }

    pub fn reset(&mut self) {
        unsafe { (self.api.reset)() }
    }

    pub fn save_state(&mut self) -> Option<Vec<u8>> {
        unsafe {
            let n = (self.api.serialize_size)();
            let mut buf = vec![0u8; n];
            (n > 0 && (self.api.serialize)(buf.as_mut_ptr().cast(), n)).then_some(buf)
        }
    }

    pub fn load_state(&mut self, data: &[u8]) -> bool {
        unsafe { (self.api.unserialize)(data.as_ptr().cast(), data.len()) }
    }

    /// Mémoire de la cartouche ; `None` pour les moteurs qui écrivent eux-mêmes leur sauvegarde.
    pub fn save_ram(&mut self) -> Option<&mut [u8]> {
        unsafe {
            let n = (self.api.memory_size)(0);
            let p = (self.api.memory_data)(0) as *mut u8;
            (n > 0 && !p.is_null()).then(|| std::slice::from_raw_parts_mut(p, n))
        }
    }
}

impl Drop for Core {
    fn drop(&mut self) {
        unsafe {
            // Dans l'ordre de RetroArch : Azahar range ses objets OpenGL tant que le jeu est encore là
            if self.hw_ready {
                if let Some(HwRender { context_destroy: Some(f), .. }) = self.hw() {
                    f();
                }
            }
            (self.api.unload_game)();
            (self.api.deinit)();
        }
        *lock(&HW) = None;
        *lock(&KEYBOARD) = None;
    }
}

/// Prévient le moteur des touches qui ont changé depuis l'image précédente.
fn send_keys() {
    let Some(KeyboardCallback { callback: Some(send) }) = *lock(&KEYBOARD) else { return };
    let changes: Vec<(bool, u32)> = {
        let mut keys = lock(&KEYS);
        let (now, before) = &mut *keys;
        let up = before.iter().filter(|k| !now.contains(k)).map(|k| (false, *k));
        let changes = up.chain(now.iter().filter(|k| !before.contains(k)).map(|k| (true, *k))).collect();
        *before = now.clone();
        changes
    };
    for (down, code) in changes {
        unsafe { send(down, code, 0, 0) };
    }
}

/// Donne à Cemu le texte tapé, caractère par caractère. Son clavier ne lit que les caractères, Entrée et Effacer.
fn send_text() {
    let Some(KeyboardCallback { callback: Some(send) }) = *lock(&KEYBOARD) else { return };
    let text = std::mem::take(&mut lock(&TYPED).0);
    for c in text.chars() {
        let code = match c {
            '\n' => 13,
            '\u{8}' => 8,
            c if c.is_control() => continue,
            c => c as u32,
        };
        if c == '\n' {
            lock(&TYPED).1 = Some(Instant::now());
            TEXT_MODE.store(false, Relaxed);
        }
        unsafe {
            send(true, code, if c.is_control() { 0 } else { code }, 0);
            send(false, code, 0, 0);
        }
    }
}

/// Moteurs déjà démarrés depuis l'ouverture de ReBoy.
static STARTED: Mutex<Vec<PathBuf>> = Mutex::new(Vec::new());

/// Certains moteurs (DeSmuME) plantent quand on les démarre une deuxième fois : leur mémoire garde des
/// restes de la partie d'avant. À partir du deuxième jeu, on ouvre donc une copie du fichier, que le
/// système charge comme un moteur tout neuf.
fn fresh_copy(core: &Path, cache: &Path) -> PathBuf {
    let mut started = lock(&STARTED);
    let n = started.iter().filter(|c| *c == core).count();
    started.push(core.to_path_buf());
    let dir = cache.join("cores");
    if n == 0 {
        // Copies des fois précédentes ; celles d'un autre ReBoy ouvert sont protégées par Windows
        if started.len() == 1 {
            let _ = std::fs::remove_dir_all(&dir);
        }
        return core.to_path_buf();
    }
    let name = core.file_name().unwrap_or_default().to_string_lossy();
    let copy = dir.join(format!("{}-{n}-{name}", std::process::id()));
    match std::fs::create_dir_all(&dir).and_then(|_| std::fs::copy(core, &copy)) {
        Ok(_) => copy,
        Err(e) => {
            eprintln!("Copie du moteur impossible : {e}");
            core.to_path_buf()
        }
    }
}

/// Met le jeu sous son nom de sauvegarde : lien si possible (instantané), sinon copie.
fn link_rom(rom: &Path, named: &Path) -> std::io::Result<()> {
    let _ = std::fs::remove_file(named);
    std::fs::hard_link(rom, named).or_else(|_| std::fs::copy(rom, named).map(|_| ()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_messages() {
        let (a, b) = (c"a.rb:5", c"erreur\nsuite");
        let args = [a.as_ptr() as usize, 6, b.as_ptr() as usize, a.as_ptr() as usize];
        assert_eq!(unsafe { format_log("%s: %.*s (%s) %s", &args) }, "a.rb:5: erreur (a.rb:5) %s");
        assert_eq!(unsafe { format_log("%d %%, %llu, %f %s", &[-3isize as usize, 5, 1, 1]) }, "-3 %, 5, %f %s");
    }

    #[test]
    fn colors() {
        assert_eq!(rgb16(0xFFFF, true), [255; 4]);
        assert_eq!(rgb16(0xF800, true), [255, 0, 0, 255]);
        assert_eq!(rgb16(0x7C00, false), [255, 0, 0, 255]);
        assert_eq!(rgb16(0x001F, false), [0, 0, 255, 255]);
    }

    #[test]
    fn c_layouts() {
        assert_eq!(std::mem::size_of::<GameInfo>(), 32);
        assert_eq!(std::mem::size_of::<AvInfo>(), 40);
        assert_eq!(std::mem::size_of::<OptionV1>(), 8 * (3 + 256 + 1));
        assert_eq!(std::mem::size_of::<HwRender>(), 64);
    }
}
