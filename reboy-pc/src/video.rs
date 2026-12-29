//! Affichage : place les écrans dans la fenêtre et applique les filtres (mêmes shaders que sur Android).

use crate::libretro::{Frame, HwRender};
use crate::platform::Platform;
use crate::settings::{ConsoleSettings, Filter, NdsLayout, Scale};
use eframe::egui::{pos2, vec2, Rect, Vec2};
use eframe::glow::{self, HasContext};
use std::collections::{HashMap, VecDeque};

/// Un écran de la console : zone de l'image (de 0 à 1) et zone dans la fenêtre (points egui).
#[derive(Clone, Copy, Debug)]
pub struct Part {
    pub src: Rect,
    pub dst: Rect,
    pub touch: bool,
}

/// Cemu met la télé sur les sept premiers dixièmes de l'image quand elle est au-dessus du GamePad.
pub const TV_PART: f32 = 0.7;
/// Écran du GamePad.
pub const GAME_PAD: (u32, u32) = (854, 480);

/// Wii U avec le GamePad sur le téléphone : la télé seule, remise en 16/9.
pub fn tv_only(area: Rect, scale: Scale) -> Vec<Part> {
    let src = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, TV_PART));
    vec![Part { src, dst: fit(vec2(1280.0, 720.0), area, scale), touch: false }]
}

/// `size` : taille de l'image, qui change d'un jeu à l'autre pour RPG Maker et la Wii U.
pub fn layout(platform: Platform, size: (u32, u32), area: Rect, s: &ConsoleSettings) -> Vec<Part> {
    let (w, h) = size;
    let unit = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
    if !platform.dual_screen() {
        // Certains jeux RPG Maker se jouent à la souris ; sur Wii U, elle touche l'écran du GamePad
        return vec![Part { src: unit, dst: fit(vec2(w as f32, h as f32), area, s.scale), touch: platform.own_size() }];
    }
    // Les deux écrans de la 3DS n'ont pas la même largeur
    let half = h as f32 / 2.0;
    let top = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 0.5));
    let bottom = bottom_screen(platform);
    let (first, second) = if s.swap_screens { (bottom, top) } else { (top, bottom) };
    let (one, two) = (vec2(w as f32 * first.width(), half), vec2(w as f32 * second.width(), half));
    let (a, b) = match s.layout {
        NdsLayout::Vertical => {
            let r = fit(vec2(one.x.max(two.x), half * 2.0), area, s.scale);
            let (a, b) = r.split_top_bottom_at_fraction(0.5);
            let centered = |r: Rect, x: f32| Rect::from_center_size(r.center(), vec2(r.width() * x / one.x.max(two.x), r.height()));
            (centered(a, one.x), centered(b, two.x))
        }
        NdsLayout::SideBySide => {
            let r = fit(vec2(one.x + two.x, half), area, s.scale);
            r.split_left_right_at_fraction(one.x / (one.x + two.x))
        }
        NdsLayout::LargeSmall => {
            let mut k = (area.height() / half).min(area.width() / (one.x + two.x * 0.35));
            if s.scale == Scale::Integer && k >= 1.0 {
                k = k.floor();
            }
            let big = one * k;
            let small = two * ((area.width() - big.x) / two.x).min(k * 0.6).max(0.0);
            let min = pos2(area.center().x - (big.x + small.x) / 2.0, area.center().y - big.y / 2.0);
            let big = Rect::from_min_size(min, big);
            (big, Rect::from_min_size(big.right_top(), small))
        }
        NdsLayout::TopFocus => {
            let big = fit(one, area, s.scale);
            let small = vec2(big.width() * two.x / one.x, big.height()) * 0.3;
            (big, Rect::from_min_size(area.max - small, small))
        }
    };
    vec![Part { src: first, dst: a, touch: s.swap_screens }, Part { src: second, dst: b, touch: !s.swap_screens }]
}

/// Zone de l'écran du bas dans l'image, de 0 à 1.
fn bottom_screen(platform: Platform) -> Rect {
    let [x, y, w, h] = platform.bottom_screen();
    Rect::from_min_size(pos2(x, y), vec2(w, h))
}

/// L'écran du bas est sur le téléphone : celui du haut prend toute la place.
pub fn top_only(platform: Platform, area: Rect, scale: Scale) -> Vec<Part> {
    let src = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 0.5));
    let (w, h) = platform.frame_size();
    vec![Part { src, dst: fit(vec2(w as f32, h as f32 / 2.0), area, scale), touch: false }]
}

/// Une image entière, par exemple celle que diffuse le téléphone.
pub fn whole(size: (u32, u32), area: Rect, scale: Scale) -> Vec<Part> {
    let src = Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0));
    vec![Part { src, dst: fit(vec2(size.0 as f32, size.1 as f32), area, scale), touch: false }]
}

fn fit(src: Vec2, area: Rect, mode: Scale) -> Rect {
    if mode == Scale::Stretch {
        return area;
    }
    let mut k = (area.width() / src.x).min(area.height() / src.y);
    if mode == Scale::Integer && k >= 1.0 {
        k = k.floor();
    }
    Rect::from_center_size(area.center(), src * k)
}

/// Plus grand côté d'une image envoyée au téléphone.
const PHONE_MAX: u32 = 1024;

fn shrunk(w: u32, h: u32) -> (u32, u32) {
    let k = (PHONE_MAX as f32 / w.max(h) as f32).min(1.0);
    (((w as f32 * k).round() as u32).max(1), ((h as f32 * k).round() as u32).max(1))
}

struct Program {
    id: glow::Program,
}

/// Image hors écran où dessinent les moteurs qui utilisent la carte graphique.
struct Target {
    fbo: glow::Framebuffer,
    tex: glow::Texture,
    depth: Option<glow::Renderbuffer>,
    size: (u32, u32),
}

/// Image en route de la carte graphique vers la mémoire.
struct Asked {
    buffer: glow::Buffer,
    done: glow::Fence,
    /// Zone et taille demandées.
    of: ([i32; 4], (u32, u32)),
}

pub struct Renderer {
    header: &'static str,
    programs: HashMap<u8, Option<Program>>,
    vao: glow::VertexArray,
    tex: glow::Texture,
    tex_size: (u32, u32),
    target: Option<Target>,
    flip: bool,
    /// Copie réduite de l'image, pour le téléphone.
    small: Option<(glow::Framebuffer, glow::Texture, (u32, u32))>,
    /// Images demandées à la carte graphique et pas encore reçues, de la plus ancienne à la plus récente.
    asked: VecDeque<Asked>,
}

impl Renderer {
    pub fn new(gl: &glow::Context) -> Result<Renderer, String> {
        let es = gl.version().is_embedded;
        unsafe {
            Ok(Renderer {
                header: if es { "#version 300 es\nprecision highp float;\n" } else { "#version 150\n" },
                programs: HashMap::new(),
                vao: gl.create_vertex_array()?,
                tex: new_texture(gl)?,
                tex_size: (0, 0),
                target: None,
                flip: false,
                small: None,
                asked: VecDeque::new(),
            })
        }
    }

    /// Crée ou agrandit l'image hors écran ; renvoie son numéro OpenGL.
    pub fn prepare_target(&mut self, gl: &glow::Context, hw: &HwRender, size: (u32, u32)) -> Result<u32, String> {
        self.flip = hw.bottom_left_origin;
        let size = (size.0.max(1), size.1.max(1));
        if let Some(t) = &self.target {
            if t.size.0 >= size.0 && t.size.1 >= size.1 {
                return Ok(t.fbo.0.get());
            }
        }
        unsafe {
            // Le moteur garde parfois le numéro du framebuffer : on agrandit sans le changer.
            let (fbo, tex, depth) = match self.target.take() {
                Some(t) => (t.fbo, t.tex, t.depth),
                None => (
                    gl.create_framebuffer()?,
                    new_texture(gl)?,
                    if hw.depth || hw.stencil { Some(gl.create_renderbuffer()?) } else { None },
                ),
            };
            let (w, h) = (size.0 as i32, size.1 as i32);
            gl.bind_texture(glow::TEXTURE_2D, Some(tex));
            gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w, h, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(None));
            let old = gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING);
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(fbo));
            gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(tex), 0);
            if let Some(d) = depth {
                gl.bind_renderbuffer(glow::RENDERBUFFER, Some(d));
                gl.renderbuffer_storage(glow::RENDERBUFFER, glow::DEPTH24_STENCIL8, w, h);
                gl.framebuffer_renderbuffer(glow::FRAMEBUFFER, glow::DEPTH_STENCIL_ATTACHMENT, glow::RENDERBUFFER, Some(d));
            }
            let status = gl.check_framebuffer_status(glow::FRAMEBUFFER);
            gl.disable(glow::SCISSOR_TEST);
            gl.clear_color(0.0, 0.0, 0.0, 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.bind_framebuffer(glow::FRAMEBUFFER, old);
            self.target = Some(Target { fbo, tex, depth, size });
            if status != glow::FRAMEBUFFER_COMPLETE {
                return Err(format!("image hors écran refusée (0x{status:x})"));
            }
            Ok(fbo.0.get())
        }
    }

    pub fn drop_target(&mut self, gl: &glow::Context) {
        self.forget_asked(gl);
        if let Some(t) = self.target.take() {
            unsafe {
                gl.delete_framebuffer(t.fbo);
                gl.delete_texture(t.tex);
                if let Some(d) = t.depth {
                    gl.delete_renderbuffer(d);
                }
            }
        }
    }

    /// Envoie l'image calculée par le processeur à la carte graphique.
    pub fn upload(&mut self, gl: &glow::Context, f: &mut Frame) {
        if f.hardware || !f.fresh || f.pixels.is_empty() {
            return;
        }
        f.fresh = false;
        unsafe {
            gl.bind_texture(glow::TEXTURE_2D, Some(self.tex));
            let (w, h) = (f.width as i32, f.height as i32);
            let data = glow::PixelUnpackData::Slice(Some(&f.pixels));
            if self.tex_size == (f.width, f.height) {
                gl.tex_sub_image_2d(glow::TEXTURE_2D, 0, 0, 0, w, h, glow::RGBA, glow::UNSIGNED_BYTE, data);
            } else {
                gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w, h, 0, glow::RGBA, glow::UNSIGNED_BYTE, data);
                self.tex_size = (f.width, f.height);
            }
        }
    }

    /// Dessine les écrans. `dst` de chaque partie est en pixels de la fenêtre, origine en haut à gauche.
    pub fn draw(&mut self, gl: &glow::Context, f: &Frame, parts: &[Part], filter: Filter, screen: [u32; 2]) {
        if f.width == 0 {
            return;
        }
        let (tex, full, flip) = match (&self.target, f.hardware) {
            (Some(t), true) => (t.tex, t.size, self.flip),
            (None, true) => return,
            _ => (self.tex, self.tex_size, false),
        };
        // Filtre refusé par la carte graphique : rendu lissé simple.
        let Some(program) = self.program(gl, filter).or_else(|| self.program(gl, Filter::Smooth)) else { return };
        let size = vec2(f.width as f32, f.height as f32);
        unsafe {
            gl.disable(glow::BLEND);
            gl.disable(glow::CULL_FACE);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::STENCIL_TEST);
            gl.disable(glow::SCISSOR_TEST);
            gl.color_mask(true, true, true, true);
            gl.use_program(Some(program));
            gl.bind_vertex_array(Some(self.vao));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, Some(tex));
            let u = |n: &str| gl.get_uniform_location(program, n);
            gl.uniform_1_i32(u("uTex").as_ref(), 0);
            gl.uniform_2_f32(u("uTexSize").as_ref(), size.x, size.y);
            gl.uniform_2_f32(u("uFull").as_ref(), full.0 as f32, full.1 as f32);
            gl.uniform_1_f32(u("uFlip").as_ref(), flip as u32 as f32);
            for p in parts.iter().filter(|p| p.dst.is_positive()) {
                let x = p.dst.min.x.round() as i32;
                let y = p.dst.min.y.round() as i32;
                let w = (p.dst.max.x.round() as i32 - x).max(1);
                let h = (p.dst.max.y.round() as i32 - y).max(1);
                gl.viewport(x, screen[1] as i32 - y - h, w, h);
                let scale = w as f32 / (p.src.width() * size.x);
                gl.uniform_1_f32(u("uScale").as_ref(), scale.max(1.0));
                gl.uniform_4_f32(u("uSrc").as_ref(), p.src.min.x, p.src.min.y, p.src.max.x, p.src.max.y);
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            gl.bind_vertex_array(None);
        }
    }

    /// Relit l'image du jeu (capture d'écran, aperçu de sauvegarde) en RGBA, tête en haut.
    pub fn read(&self, gl: &glow::Context, f: &Frame) -> Option<(u32, u32, Vec<u8>)> {
        if !f.hardware {
            return (!f.pixels.is_empty()).then(|| (f.width, f.height, f.pixels.clone()));
        }
        let t = self.target.as_ref()?;
        let (w, h) = (f.width.min(t.size.0), f.height.min(t.size.1));
        let row = w as usize * 4;
        let mut px = vec![0u8; row * h as usize];
        unsafe {
            let old = gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING);
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(t.fbo));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
            gl.read_pixels(0, 0, w as i32, h as i32, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::Slice(Some(&mut px)));
            gl.bind_framebuffer(glow::FRAMEBUFFER, old);
        }
        if self.flip {
            px = px.chunks_exact(row).rev().flatten().copied().collect();
        }
        px.chunks_exact_mut(4).for_each(|p| p[3] = 255);
        Some((w, h, px))
    }

    /// Image du jeu pour le téléphone, en RGBA, tête en haut : l'écran du bas, ou tout (`whole`).
    /// `scale` limite la définition des consoles à deux écrans, à `scale` fois celle d'origine.
    pub fn read_for_phone(&mut self, gl: &glow::Context, f: &Frame, platform: Platform, whole: bool, scale: u32) -> Option<(u32, u32, Vec<u8>)> {
        let (w, h) = (f.width, f.height);
        if w == 0 || h == 0 {
            return None;
        }
        let dual = platform.dual_screen();
        let native = platform.frame_size();
        let [x, y, ww, _] = if whole { [0.0, 0.0, 1.0, 1.0] } else { platform.bottom_screen() };
        let part = |size: u32, k: f32| (size as f32 * k).round() as u32;
        let (left, top, width) = (part(w, x), part(h, y), part(w, ww));
        if !f.hardware {
            // Image calculée par le processeur : déjà en mémoire, réduite s'il le faut en sautant des pixels
            let step = if dual { (w / (native.0 * scale)).max(1) } else { w.max(h).div_ceil(PHONE_MAX) };
            let (row, px) = (w as usize * 4, &f.pixels);
            if step == 1 && width == w {
                return px.get(row * top as usize..row * h as usize).map(|p| (w, h - top, p.to_vec()));
            }
            let (sw, sh) = (width / step, (h - top) / step);
            let mut out = Vec::with_capacity((sw * sh * 4) as usize);
            for y in 0..sh {
                let line = px.get((top + y * step) as usize * row..)?.get(..row)?;
                (0..sw).for_each(|x| out.extend(&line[(left + x * step) as usize * 4..][..4]));
            }
            return Some((sw, sh, out));
        }
        let t = self.target.as_ref()?;
        let (fbo, fw, fh) = (t.fbo, w.min(t.size.0) as i32, h.min(t.size.1) as i32);
        let size = if dual {
            let k = (w / native.0).clamp(1, scale);
            (part(native.0 * k, ww), if whole { native.1 * k } else { native.1 / 2 * k })
        } else {
            shrunk(w, h)
        };
        // Le moteur dessine parfois à l'envers ; la copie remet l'image tête en haut. Dans ce cas la moitié
        // du bas est au début de la mémoire.
        let (y0, y1) = match (self.flip, whole) {
            (true, true) => (fh, 0),
            (true, false) => (fh / 2, 0),
            (false, true) => (0, fh),
            (false, false) => (fh / 2, fh),
        };
        self.copy(gl, Some(fbo), [left as i32, y0, (left + width).min(fw as u32) as i32, y1], size, true)
    }

    /// L'écran du GamePad seul, pour le téléphone : l'image du jeu à partir de la hauteur `from` (de 0 à 1).
    pub fn read_game_pad(&mut self, gl: &glow::Context, f: &Frame, from: f32, size: (u32, u32)) -> Option<(u32, u32, Vec<u8>)> {
        let t = self.target.as_ref().filter(|_| f.hardware && f.width > 0)?;
        let (fbo, w, h) = (t.fbo, f.width.min(t.size.0) as i32, f.height.min(t.size.1) as i32);
        let y = (h as f32 * from) as i32;
        let zone = if self.flip { [0, h - y, w, 0] } else { [0, y, w, h] };
        self.copy(gl, Some(fbo), zone, size, true)
    }

    /// Ce que montre la fenêtre, pour le téléphone. À appeler une fois tout le reste dessiné.
    pub fn read_window(&mut self, gl: &glow::Context, screen: [u32; 2]) -> Option<(u32, u32, Vec<u8>)> {
        if screen.contains(&0) {
            return None;
        }
        let window = unsafe { gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING) };
        self.copy(gl, window, [0, screen[1] as i32, screen[0] as i32, 0], shrunk(screen[0], screen[1]), false)
    }

    /// Relit la zone [x0, y0, x1, y1] d'une image de la carte graphique, mise à la taille `size`.
    /// `later` : sans attendre la carte graphique, qui ralentirait le jeu ; l'image reçue est alors celle d'avant,
    /// ou rien si elle n'est pas prête.
    fn copy(&mut self, gl: &glow::Context, from: Option<glow::Framebuffer>, zone: [i32; 4], size: (u32, u32), later: bool) -> Option<(u32, u32, Vec<u8>)> {
        let (w, h) = (size.0 as i32, size.1 as i32);
        unsafe {
            let old = gl.get_parameter_framebuffer(glow::FRAMEBUFFER_BINDING);
            if self.small.is_none_or(|s| s.2 != size) {
                let (fbo, tex) = match self.small.take() {
                    Some((f, t, _)) => (f, t),
                    None => (gl.create_framebuffer().ok()?, new_texture(gl).ok()?),
                };
                gl.bind_texture(glow::TEXTURE_2D, Some(tex));
                gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w, h, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(None));
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(fbo));
                gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(tex), 0);
                self.small = Some((fbo, tex, size));
            }
            let small = self.small?.0;
            gl.disable(glow::SCISSOR_TEST);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, from);
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(small));
            gl.color_mask(true, true, true, true);
            gl.blit_framebuffer(zone[0], zone[1], zone[2], zone[3], 0, 0, w, h, glow::COLOR_BUFFER_BIT, glow::LINEAR);
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(small));
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 1);
            if later {
                let px = self.read_later(gl, zone, size);
                gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
                gl.bind_framebuffer(glow::FRAMEBUFFER, old);
                return px.map(|px| (size.0, size.1, px));
            }
            let mut px = vec![0u8; (size.0 * size.1 * 4) as usize];
            gl.read_pixels(0, 0, w, h, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::Slice(Some(&mut px)));
            gl.bind_framebuffer(glow::FRAMEBUFFER, old);
            Some((size.0, size.1, px))
        }
    }

    /// Demande l'image active, et rend la plus ancienne déjà demandée si elle est arrivée.
    unsafe fn read_later(&mut self, gl: &glow::Context, zone: [i32; 4], size: (u32, u32)) -> Option<Vec<u8>> {
        let len = (size.0 * size.1 * 4) as i32;
        // Autre écran ou autre définition : les images en route ne servent plus
        if self.asked.back().is_some_and(|a| a.of != (zone, size)) {
            self.forget_asked(gl);
        }
        // La carte graphique a trop de retard : on lui laisse finir ce qu'elle a
        if self.asked.len() < 3 {
            let buffer = gl.create_buffer().ok()?;
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(buffer));
            gl.buffer_data_size(glow::PIXEL_PACK_BUFFER, len, glow::STREAM_READ);
            gl.read_pixels(0, 0, size.0 as i32, size.1 as i32, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::BufferOffset(0));
            match gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0) {
                Ok(done) => self.asked.push_back(Asked { buffer, done, of: (zone, size) }),
                Err(_) => gl.delete_buffer(buffer),
            }
        }
        let ready = |a: &Asked| matches!(gl.client_wait_sync(a.done, glow::SYNC_FLUSH_COMMANDS_BIT, 0), glow::ALREADY_SIGNALED | glow::CONDITION_SATISFIED);
        let mut px = None;
        // La plus récente de celles qui sont arrivées
        while self.asked.front().is_some_and(ready) {
            let a = self.asked.pop_front()?;
            if !self.asked.front().is_some_and(ready) {
                gl.bind_buffer(glow::PIXEL_PACK_BUFFER, Some(a.buffer));
                let data = gl.map_buffer_range(glow::PIXEL_PACK_BUFFER, 0, len, glow::MAP_READ_BIT);
                if !data.is_null() {
                    px = Some(std::slice::from_raw_parts(data, len as usize).to_vec());
                    gl.unmap_buffer(glow::PIXEL_PACK_BUFFER);
                }
            }
            gl.delete_sync(a.done);
            gl.delete_buffer(a.buffer);
        }
        px
    }

    fn forget_asked(&mut self, gl: &glow::Context) {
        for a in self.asked.drain(..) {
            unsafe {
                gl.delete_sync(a.done);
                gl.delete_buffer(a.buffer);
            }
        }
    }

    fn program(&mut self, gl: &glow::Context, filter: Filter) -> Option<glow::Program> {
        let header = self.header;
        self.programs
            .entry(filter as u8)
            .or_insert_with(|| match link(gl, &format!("{header}{VERTEX}"), &format!("{header}{COMMON}{}", fragment(filter))) {
                Ok(id) => Some(Program { id }),
                Err(e) => {
                    eprintln!("Filtre {filter:?} : {e}");
                    None
                }
            })
            .as_ref()
            .map(|p| p.id)
    }
}

/// L'interface dessine dans une zone limitée ; un moteur s'attend à pouvoir dessiner partout.
/// Elle laisse aussi son programme actif, et OpenGL ignore alors les « pipelines » dont Azahar se sert :
/// rien de ce que dessine la puce de la 3DS n'apparaîtrait.
pub fn before_core(gl: &glow::Context) {
    unsafe {
        gl.disable(glow::SCISSOR_TEST);
        gl.disable(glow::FRAMEBUFFER_SRGB);
        gl.use_program(None);
    }
}

/// Un moteur laisse l'état OpenGL dans son propre désordre : on remet ce dont l'interface dépend
/// et qu'elle ne remet pas elle-même.
pub fn restore_gl(gl: &glow::Context) {
    unsafe {
        gl.use_program(None);
        gl.bind_vertex_array(None);
        gl.bind_buffer(glow::ARRAY_BUFFER, None);
        gl.bind_buffer(glow::PIXEL_UNPACK_BUFFER, None);
        gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
        gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 4);
        gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, 0);
        gl.pixel_store_i32(glow::UNPACK_SKIP_ROWS, 0);
        gl.pixel_store_i32(glow::UNPACK_SKIP_PIXELS, 0);
        gl.disable(glow::STENCIL_TEST);
        gl.disable(glow::DEPTH_TEST);
        gl.disable(glow::POLYGON_OFFSET_FILL);
        gl.depth_mask(true);
        gl.stencil_mask(0xff);
        if !gl.version().is_embedded {
            gl.disable(glow::COLOR_LOGIC_OP);
            gl.disable(glow::CLIP_DISTANCE0);
            gl.disable(glow::CLIP_DISTANCE1);
        }
        let v = gl.version();
        for unit in (0..8).rev() {
            gl.active_texture(glow::TEXTURE0 + unit);
            gl.bind_texture(glow::TEXTURE_2D, None);
            if v.is_embedded || (v.major, v.minor) >= (3, 3) {
                gl.bind_sampler(unit, None);
            }
        }
    }
}

unsafe fn new_texture(gl: &glow::Context) -> Result<glow::Texture, String> {
    let t = gl.create_texture()?;
    gl.bind_texture(glow::TEXTURE_2D, Some(t));
    for (k, v) in [
        (glow::TEXTURE_MIN_FILTER, glow::LINEAR),
        (glow::TEXTURE_MAG_FILTER, glow::LINEAR),
        (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE),
        (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE),
    ] {
        gl.tex_parameter_i32(glow::TEXTURE_2D, k, v as i32);
    }
    Ok(t)
}

fn link(gl: &glow::Context, vertex: &str, fragment: &str) -> Result<glow::Program, String> {
    unsafe {
        let p = gl.create_program()?;
        for (kind, src) in [(glow::VERTEX_SHADER, vertex), (glow::FRAGMENT_SHADER, fragment)] {
            let s = gl.create_shader(kind)?;
            gl.shader_source(s, src);
            gl.compile_shader(s);
            if !gl.get_shader_compile_status(s) {
                return Err(gl.get_shader_info_log(s));
            }
            gl.attach_shader(p, s);
            gl.delete_shader(s);
        }
        gl.link_program(p);
        if gl.get_program_link_status(p) { Ok(p) } else { Err(gl.get_program_info_log(p)) }
    }
}

const VERTEX: &str = "
uniform vec4 uSrc;
out vec2 vUv;
void main() {
    vec2 c = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vUv = mix(uSrc.xy, uSrc.zw, vec2(c.x, 1.0 - c.y));
    gl_Position = vec4(c * 2.0 - 1.0, 0.0, 1.0);
}
";

/// `at` ne lit jamais hors de l'écran affiché : les deux écrans d'une console ne débordent pas l'un sur l'autre.
const COMMON: &str = "
uniform sampler2D uTex;
uniform vec2 uTexSize;
uniform vec2 uFull;
uniform float uFlip;
uniform float uScale;
uniform vec4 uSrc;
in vec2 vUv;
out vec4 color;
vec3 at(vec2 t) {
    t = clamp(t, uSrc.xy * uTexSize + 0.5, uSrc.zw * uTexSize - 0.5);
    t.y = mix(t.y, uTexSize.y - t.y, uFlip);
    return texture(uTex, t / uFull).rgb;
}
vec3 pixelAt(vec2 cell) { return at(cell + 0.5); }
";

fn fragment(f: Filter) -> &'static str {
    match f {
        Filter::Sharp => {
            "
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 base = floor(texel);
    vec2 dist = fract(texel) - 0.5;
    vec2 range = vec2(0.5 - 0.5 / uScale);
    vec2 f = (dist - clamp(dist, -range, range)) * uScale + 0.5;
    color = vec4(at(base + f), 1.0);
}"
        }
        Filter::Smooth => "void main() { color = vec4(at(vUv * uTexSize), 1.0); }",
        Filter::Anime4k => {
            "
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
void main() {
    vec2 t = vUv * uTexSize;
    vec3 c  = at(t);
    vec3 n  = at(t + vec2(0.0, -0.75));
    vec3 s  = at(t + vec2(0.0,  0.75));
    vec3 e  = at(t + vec2( 0.75, 0.0));
    vec3 w  = at(t + vec2(-0.75, 0.0));
    vec3 nw = at(t + vec2(-0.75, -0.75));
    vec3 ne = at(t + vec2( 0.75, -0.75));
    vec3 sw = at(t + vec2(-0.75,  0.75));
    vec3 se = at(t + vec2( 0.75,  0.75));
    float lc = luma(c), ln = luma(n), ls = luma(s), le = luma(e), lw = luma(w);
    float gx = abs((luma(ne) + 2.0 * le + luma(se)) - (luma(nw) + 2.0 * lw + luma(sw)));
    float gy = abs((luma(sw) + 2.0 * ls + luma(se)) - (luma(nw) + 2.0 * ln + luma(ne)));
    float edge = clamp(sqrt(gx * gx + gy * gy) * 2.0, 0.0, 1.0);
    vec3 blur = (n + s + e + w + 0.5 * (nw + ne + sw + se)) / 6.0;
    vec3 minC = min(c, min(min(n, s), min(e, w)));
    vec3 maxC = max(c, max(max(n, s), max(e, w)));
    vec3 sharpened = clamp(c + (c - blur) * mix(0.45, 1.35, edge), minC, maxC);
    float lMin = min(lc, min(min(ln, ls), min(le, lw)));
    float lMax = max(lc, max(max(ln, ls), max(le, lw)));
    float thin = clamp((lMax - lMin) * 0.55 * edge, 0.0, 0.22);
    vec3 col = mix(sharpened, sharpened * (1.0 - thin), step(lc, (lMin + lMax) * 0.5));
    color = vec4(clamp(col, 0.0, 1.0), 1.0);
}"
        }
        Filter::Hq => {
            "
bool same(vec3 a, vec3 b) { return dot(abs(a - b), vec3(1.0)) < 0.12; }
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 cell = floor(texel);
    vec2 f = fract(texel);
    vec3 P = pixelAt(cell);
    vec3 A = pixelAt(cell + vec2(0.0, -1.0));
    vec3 B = pixelAt(cell + vec2(1.0, 0.0));
    vec3 C = pixelAt(cell + vec2(-1.0, 0.0));
    vec3 D = pixelAt(cell + vec2(0.0, 1.0));
    float aa = 0.5 / uScale + 0.02;
    vec3 col = P;
    if (same(C, A) && !same(C, D) && !same(A, B)) col = mix(col, A, 1.0 - smoothstep(0.5 - aa, 0.5 + aa, f.x + f.y));
    if (same(A, B) && !same(A, C) && !same(B, D)) col = mix(col, B, 1.0 - smoothstep(0.5 - aa, 0.5 + aa, (1.0 - f.x) + f.y));
    if (same(D, C) && !same(D, B) && !same(C, A)) col = mix(col, C, 1.0 - smoothstep(0.5 - aa, 0.5 + aa, f.x + (1.0 - f.y)));
    if (same(B, D) && !same(B, A) && !same(D, C)) col = mix(col, D, 1.0 - smoothstep(0.5 - aa, 0.5 + aa, (1.0 - f.x) + (1.0 - f.y)));
    color = vec4(col, 1.0);
}"
        }
        Filter::Lcd => {
            "
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 f = fract(texel);
    vec3 col = pixelAt(floor(texel));
    float w = clamp(1.2 / uScale, 0.04, 0.5);
    vec2 g = smoothstep(0.0, w, f) * smoothstep(0.0, w, 1.0 - f);
    col *= mix(0.55, 1.0, g.x * g.y);
    color = vec4(min(col * 1.12, 1.0), 1.0);
}"
        }
        Filter::Crt => {
            "
void main() {
    vec2 texel = vUv * uTexSize;
    float dx = fract(texel.x) - 0.5;
    float rx = 0.5 - 0.5 / uScale;
    float fx = (dx - clamp(dx, -rx, rx)) * uScale + 0.5;
    vec3 col = at(vec2(floor(texel.x) + fx, floor(texel.y) + 0.5));
    float dy = fract(texel.y) - 0.5;
    col *= mix(1.0, exp(-dy * dy * 10.0), clamp((uScale - 1.5) / 2.0, 0.0, 0.85));
    float m = mod(floor(gl_FragCoord.x), 3.0);
    vec3 mask = m < 1.0 ? vec3(1.0, 0.75, 0.75) : (m < 2.0 ? vec3(0.75, 1.0, 0.75) : vec3(0.75, 0.75, 1.0));
    color = vec4(min(col * mask * 1.35, 1.0), 1.0);
}"
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn layouts_stay_inside_window() {
        let area = Rect::from_min_size(pos2(0.0, 0.0), vec2(1280.0, 720.0));
        for p in Platform::ALL {
            for l in NdsLayout::ALL {
                for scale in Scale::ALL {
                    let s = ConsoleSettings { layout: l, scale, ..Default::default() };
                    for part in layout(p, p.frame_size(), area, &s) {
                        assert!(area.expand(0.5).contains_rect(part.dst), "{p:?} {l:?} {scale:?} {:?}", part.dst);
                    }
                }
            }
        }
    }

    #[test]
    fn touch_screen_is_always_the_bottom_one() {
        let area = Rect::from_min_size(pos2(0.0, 0.0), vec2(1000.0, 700.0));
        for (p, swap) in [(Platform::Nds, false), (Platform::Nds, true), (Platform::N3ds, false), (Platform::N3ds, true)] {
            let s = ConsoleSettings { swap_screens: swap, ..Default::default() };
            let t: Vec<_> = layout(p, p.frame_size(), area, &s).into_iter().filter(|p| p.touch).collect();
            assert_eq!(t.len(), 1);
            assert_eq!(t[0].src.min.y, 0.5);
        }
    }

    #[test]
    fn screens_keep_their_shape() {
        let area = Rect::from_min_size(pos2(0.0, 0.0), vec2(1366.0, 700.0));
        for (l, swap) in NdsLayout::ALL.into_iter().flat_map(|l| [(l, false), (l, true)]) {
            let s = ConsoleSettings { layout: l, swap_screens: swap, ..Default::default() };
            for (p, top) in [(Platform::Nds, 256.0 / 192.0), (Platform::N3ds, 400.0 / 240.0)] {
                for part in layout(p, p.frame_size(), area, &s) {
                    let want = if part.src.min.y == 0.0 { top } else { 4.0 / 3.0 };
                    assert!((part.dst.width() / part.dst.height() - want).abs() < 0.01, "{p:?} {l:?} {swap} {part:?}");
                }
            }
        }
    }
}
