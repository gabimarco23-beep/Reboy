//! Fonds personnels : image fixe, GIF ou WebP animé, vidéo en boucle sans le son.
//! Le fichier est lu dans un fil à part, image par image, pour ne jamais retenir l'interface.

use eframe::egui::{ColorImage, Context, TextureHandle, TextureOptions};
use image::codecs::{gif::GifDecoder, webp::WebPDecoder};
use image::{AnimationDecoder, DynamicImage, ImageDecoder, ImageFormat, ImageReader};
use std::collections::HashMap;
use std::fs::File;
use std::io::BufReader;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{sync_channel, Receiver, TryRecvError};
use std::time::{Duration, Instant};

pub const IMAGES: [&str; 5] = ["png", "jpg", "jpeg", "gif", "webp"];
pub const VIDEOS: [&str; 7] = ["mp4", "m4v", "mov", "mkv", "webm", "avi", "wmv"];

/// Reçoit une image et le temps qui la sépare de la précédente ; faux pour arrêter.
type Emit<'a> = &'a mut dyn FnMut(ColorImage, Duration) -> bool;

/// Lit le fichier en boucle jusqu'à ce que `emit` réponde faux. Une image fixe n'est donnée qu'une fois.
fn play(path: &Path, max: u32, emit: Emit) -> Result<(), String> {
    let open = || File::open(path).map(BufReader::new).map_err(|e| format!("fichier introuvable ({e})"));
    open()?;
    let format = ImageReader::open(path).ok().and_then(|r| r.with_guessed_format().ok()).and_then(|r| r.format());
    let known = path.extension().is_some_and(|e| VIDEOS.iter().any(|v| e.eq_ignore_ascii_case(v)));
    let bad = |e: image::ImageError| e.to_string();
    match format {
        Some(ImageFormat::Gif) => animate(|| GifDecoder::new(open()?).map_err(bad), max, emit),
        Some(ImageFormat::WebP) if WebPDecoder::new(open()?).is_ok_and(|d| d.has_animation()) => animate(|| WebPDecoder::new(open()?).map_err(bad), max, emit),
        Some(_) if !known => {
            let mut decoder = ImageReader::open(path).and_then(|r| r.with_guessed_format()).map_err(|e| e.to_string())?.into_decoder().map_err(bad)?;
            // Photo prise téléphone tourné
            let turn = decoder.orientation().map_err(bad)?;
            let mut img = DynamicImage::from_decoder(decoder).map_err(bad)?;
            img.apply_orientation(turn);
            emit(shrink(img, max), Duration::ZERO);
            Ok(())
        }
        _ => video::play(path, max, emit),
    }
}

fn shrink(img: DynamicImage, max: u32) -> ColorImage {
    let img = if img.width().max(img.height()) > max { img.thumbnail(max, max) } else { img }.to_rgba8();
    ColorImage::from_rgba_unmultiplied([img.width() as usize, img.height() as usize], &img)
}

fn animate<'d, D: AnimationDecoder<'d>>(open: impl Fn() -> Result<D, String>, max: u32, emit: Emit) -> Result<(), String> {
    let mut wait = Duration::ZERO;
    loop {
        let mut count = 0;
        for frame in open()?.into_frames() {
            // Fin de fichier abîmée : on garde ce qui a pu être lu
            let Ok(frame) = frame else { break };
            let delay = Duration::from(frame.delay());
            if !emit(shrink(frame.into_buffer().into(), max), wait) {
                return Ok(());
            }
            // Comme les navigateurs : une durée absente ou minuscule vaut un dixième de seconde
            wait = if delay <= Duration::from_millis(10) { Duration::from_millis(100) } else { delay };
            count += 1;
        }
        match count {
            0 => return Err("aucune image lisible".into()),
            1 => return Ok(()),
            _ => {}
        }
    }
}

/// Fond en cours de lecture. Le fil de lecture attend quand personne ne prend ses images, et s'arrête avec lui.
pub struct Player {
    pub path: PathBuf,
    frames: Receiver<Result<(ColorImage, Duration), String>>,
    next: Option<(ColorImage, Duration)>,
    shown_at: Instant,
    count: u64,
    pub texture: Option<TextureHandle>,
}

impl Player {
    pub fn new(path: PathBuf) -> Player {
        let (tx, frames) = sync_channel(3);
        let file = path.clone();
        std::thread::spawn(move || {
            if let Err(e) = play(&file, 1920, &mut |img, wait| tx.send(Ok((img, wait))).is_ok()) {
                let _ = tx.send(Err(e));
            }
        });
        Player { path, frames, next: None, shown_at: Instant::now(), count: 0, texture: None }
    }

    /// Une seule image : elle a droit au zoom lent.
    pub fn is_still(&self) -> bool {
        self.count < 2
    }

    /// Affiche l'image du moment. Rend une erreur, une seule fois, si le fichier ne se lit pas.
    pub fn update(&mut self, ctx: &Context) -> Option<String> {
        let now = Instant::now();
        let mut current = None;
        let mut error = None;
        loop {
            if self.next.is_none() {
                match self.frames.try_recv() {
                    Ok(Ok(f)) => self.next = Some(f),
                    Ok(Err(e)) => error = Some(e),
                    Err(TryRecvError::Empty | TryRecvError::Disconnected) => {}
                }
            }
            let Some((img, wait)) = self.next.take() else { break };
            let due = self.shown_at + wait;
            if self.count > 0 && now < due {
                self.next = Some((img, wait));
                break;
            }
            // Après une pause (un jeu, une fenêtre cachée), on reprend sans rattraper le retard
            self.shown_at = if self.count == 0 || now - due > Duration::from_millis(250) { now } else { due };
            self.count += 1;
            current = Some(img);
        }
        if let Some(img) = current {
            match &mut self.texture {
                Some(t) => t.set(img, TextureOptions::LINEAR),
                t => *t = Some(ctx.load_texture("fond", img, TextureOptions::LINEAR)),
            }
        }
        error
    }
}

/// Vignettes du choix du fond.
#[derive(Default)]
pub struct Thumbs(HashMap<PathBuf, Thumb>);

enum Thumb {
    Loading(Receiver<ColorImage>),
    Ready(TextureHandle),
    Unreadable,
}

impl Thumbs {
    pub fn get(&mut self, ctx: &Context, path: &Path) -> Option<TextureHandle> {
        let thumb = self.0.entry(path.to_path_buf()).or_insert_with(|| {
            let (tx, rx) = sync_channel(1);
            let (file, ctx) = (path.to_path_buf(), ctx.clone());
            std::thread::spawn(move || {
                if let Some(img) = thumbnail(&file) {
                    let _ = tx.send(img);
                }
                drop(tx);
                ctx.request_repaint();
            });
            Thumb::Loading(rx)
        });
        if let Thumb::Loading(rx) = thumb {
            match rx.try_recv() {
                Ok(img) => *thumb = Thumb::Ready(ctx.load_texture("vignette", img, TextureOptions::LINEAR)),
                Err(TryRecvError::Disconnected) => *thumb = Thumb::Unreadable,
                Err(TryRecvError::Empty) => {}
            }
        }
        match thumb {
            Thumb::Ready(t) => Some(t.clone()),
            _ => None,
        }
    }
}

/// Image prise après une seconde : beaucoup de vidéos commencent par du noir.
fn thumbnail(path: &Path) -> Option<ColorImage> {
    let (mut last, mut time, mut count) = (None, Duration::ZERO, 0);
    let _ = play(path, 320, &mut |img, wait| {
        last = Some(img);
        time += wait;
        count += 1;
        time < Duration::from_secs(1) && count < 120
    });
    last
}

#[cfg(not(windows))]
mod video {
    pub fn play(_: &std::path::Path, _: u32, _: super::Emit) -> Result<(), String> {
        Err("les vidéos ne sont lues que sous Windows".into())
    }
}

/// Lecture par Media Foundation, le lecteur vidéo de Windows : rien à livrer avec ReBoy.
/// Ses bibliothèques sont ouvertes à la demande, car les éditions « N » de Windows ne les ont pas.
#[cfg(windows)]
mod video {
    use super::Emit;
    use eframe::egui::{Color32, ColorImage};
    use libloading::Library;
    use std::ffi::c_void;
    use std::path::Path;
    use std::time::Duration;
    use windows::core::{Error, Interface, Type, GUID, HRESULT, HSTRING};
    use windows::Win32::Media::MediaFoundation::*;
    use windows::Win32::System::Com::StructuredStorage::PROPVARIANT;
    use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_MULTITHREADED};

    const STREAM: u32 = MF_SOURCE_READER_FIRST_VIDEO_STREAM.0 as u32;

    struct Api {
        platform: Library,
        reader: Library,
    }

    impl Api {
        unsafe fn start() -> Result<Api, String> {
            let missing = |_| "Windows n'a pas son lecteur vidéo : installe le « Media Feature Pack »".to_string();
            let api = Api { platform: Library::new("mfplat.dll").map_err(missing)?, reader: Library::new("mfreadwrite.dll").map_err(missing)? };
            let start = api.platform.get::<unsafe extern "system" fn(u32, u32) -> HRESULT>(b"MFStartup\0").map_err(missing)?;
            start(MF_VERSION, 0).ok().map_err(|e| e.message())?;
            Ok(api)
        }

        unsafe fn stop(&self) {
            if let Ok(f) = self.platform.get::<unsafe extern "system" fn() -> HRESULT>(b"MFShutdown\0") {
                let _ = f();
            }
        }

        unsafe fn attributes(&self) -> Result<IMFAttributes, Error> {
            let f = self.platform.get::<unsafe extern "system" fn(*mut *mut c_void, u32) -> HRESULT>(b"MFCreateAttributes\0").map_err(absent)?;
            let mut p = std::ptr::null_mut();
            f(&mut p, 1).ok()?;
            Type::from_abi(p)
        }

        unsafe fn media_type(&self) -> Result<IMFMediaType, Error> {
            let f = self.platform.get::<unsafe extern "system" fn(*mut *mut c_void) -> HRESULT>(b"MFCreateMediaType\0").map_err(absent)?;
            let mut p = std::ptr::null_mut();
            f(&mut p).ok()?;
            Type::from_abi(p)
        }

        unsafe fn open(&self, path: &Path, options: &IMFAttributes) -> Result<IMFSourceReader, Error> {
            type Open = unsafe extern "system" fn(*const u16, *mut c_void, *mut *mut c_void) -> HRESULT;
            let f = self.reader.get::<Open>(b"MFCreateSourceReaderFromURL\0").map_err(absent)?;
            let mut p = std::ptr::null_mut();
            f(HSTRING::from(path).as_ptr(), options.as_raw(), &mut p).ok()?;
            Type::from_abi(p)
        }
    }

    fn absent(_: libloading::Error) -> Error {
        Error::from_hresult(HRESULT(0x8007007Fu32 as i32)) // ERROR_PROC_NOT_FOUND
    }

    pub fn play(path: &Path, max: u32, emit: Emit) -> Result<(), String> {
        // Tout reste dans ce fil, qui n'a pas d'autre usage de COM
        unsafe {
            CoInitializeEx(None, COINIT_MULTITHREADED).ok().map_err(|e| e.message())?;
            let result = Api::start().and_then(|api| {
                let r = read(&api, path, max, emit).map_err(|e| {
                    eprintln!("Vidéo {} : {e}", path.display());
                    "Windows ne sait pas lire cette vidéo, essaie un MP4 (H.264)".to_string()
                });
                api.stop();
                r
            });
            CoUninitialize();
            result
        }
    }

    /// Image de la vidéo une fois décodée : largeur, hauteur et pas d'une ligne.
    unsafe fn layout(reader: &IMFSourceReader) -> Result<(usize, usize, i32), Error> {
        let t = reader.GetCurrentMediaType(STREAM)?;
        let size = t.GetUINT64(&MF_MT_FRAME_SIZE)?;
        let w = (size >> 32) as usize;
        Ok((w, size as u32 as usize, t.GetUINT32(&MF_MT_DEFAULT_STRIDE).map_or(w as i32 * 4, |s| s as i32)))
    }

    unsafe fn read(api: &Api, path: &Path, max: u32, emit: Emit) -> Result<(), Error> {
        let options = api.attributes()?;
        // Conversion en RVB et mise à l'échelle faites par Windows
        options.SetUINT32(&MF_SOURCE_READER_ENABLE_ADVANCED_VIDEO_PROCESSING, 1)?;
        let reader = api.open(path, &options)?;
        reader.SetStreamSelection(MF_SOURCE_READER_ALL_STREAMS.0 as u32, false)?;
        reader.SetStreamSelection(STREAM, true)?;
        let native = reader.GetNativeMediaType(STREAM, 0)?;
        let size = native.GetUINT64(&MF_MT_FRAME_SIZE)?;
        let mut turn = native.GetUINT32(&MF_MT_VIDEO_ROTATION).unwrap_or(0);
        let (w, h) = ((size >> 32) as u32, size as u32);

        let wanted = api.media_type()?;
        wanted.SetGUID(&MF_MT_MAJOR_TYPE, &MFMediaType_Video)?;
        wanted.SetGUID(&MF_MT_SUBTYPE, &MFVideoFormat_RGB32)?;
        // Vidéo tournée : gardée à sa taille, pour ne pas mélanger rotation et mise à l'échelle
        if w.max(h) > max && turn == 0 {
            let small = |n: u32| ((n as u64 * max as u64 / w.max(h) as u64) as u32 & !1).max(2) as u64;
            wanted.SetUINT64(&MF_MT_FRAME_SIZE, small(w) << 32 | small(h))?;
        }
        reader.SetCurrentMediaType(STREAM, None, &wanted)?;
        let mut shape = layout(&reader)?;
        // Largeur et hauteur déjà échangées : Windows l'a remise droite lui-même
        if (w > h) != (shape.0 > shape.1) {
            turn = 0;
        }
        eprintln!("Vidéo {} : {w}x{h}, à tourner de {turn}, rendue en {}x{}", path.display(), shape.0, shape.1);
        let (mut last, mut count) = (None, 0u32);
        loop {
            let (mut flags, mut time, mut sample) = (0u32, 0i64, None);
            reader.ReadSample(STREAM, 0, None, Some(&mut flags), Some(&mut time), Some(&mut sample))?;
            if flags & MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED.0 as u32 != 0 {
                shape = layout(&reader)?;
            }
            if let Some(sample) = sample {
                // Temps en centaines de nanosecondes ; au début d'un tour, un trentième de seconde
                let wait = last.map_or(333_333, |l: i64| (time - l).max(0)) as u64;
                last = Some(time);
                count += 1;
                if !emit(picture(&sample, shape, turn)?, Duration::from_nanos(wait * 100)) {
                    return Ok(());
                }
            }
            if flags & MF_SOURCE_READERF_ERROR.0 as u32 != 0 {
                return Err(Error::from_hresult(MF_E_INVALID_STREAM_DATA));
            }
            if flags & MF_SOURCE_READERF_ENDOFSTREAM.0 as u32 != 0 {
                match count {
                    0 => return Err(Error::from_hresult(MF_E_INVALID_STREAM_DATA)),
                    1 => return Ok(()),
                    _ => {}
                }
                (last, count) = (None, 0);
                reader.SetCurrentPosition(&GUID::zeroed(), &PROPVARIANT::from(0i64))?;
            }
        }
    }

    unsafe fn picture(sample: &IMFSample, (w, h, stride): (usize, usize, i32), turn: u32) -> Result<ColorImage, Error> {
        let buffer = sample.ConvertToContiguousBuffer()?;
        let (mut data, mut len) = (std::ptr::null_mut(), 0u32);
        buffer.Lock(&mut data, None, Some(&mut len))?;
        let bytes = std::slice::from_raw_parts(data, len as usize);
        let step = stride.unsigned_abs() as usize;
        let complete = step >= w * 4 && bytes.len() >= step * h;
        let img = complete.then(|| {
            let pixel = |x: usize, y: usize| {
                // Pas négatif : la première ligne en mémoire est celle du bas
                let line = if stride < 0 { h - 1 - y } else { y };
                let p = &bytes[line * step + x * 4..];
                Color32::from_rgb(p[2], p[1], p[0])
            };
            turned(w, h, turn, pixel)
        });
        buffer.Unlock()?;
        img.ok_or_else(|| Error::from_hresult(MF_E_BUFFERTOOSMALL))
    }

    /// Vidéo filmée téléphone tourné : à remettre droite de `turn` degrés, dans le sens des aiguilles.
    fn turned(w: usize, h: usize, turn: u32, pixel: impl Fn(usize, usize) -> Color32) -> ColorImage {
        let (ow, oh) = if turn % 180 == 90 { (h, w) } else { (w, h) };
        let mut pixels = Vec::with_capacity(w * h);
        for y in 0..oh {
            for x in 0..ow {
                pixels.push(match turn {
                    90 => pixel(y, h - 1 - x),
                    180 => pixel(w - 1 - x, h - 1 - y),
                    270 => pixel(w - 1 - y, x),
                    _ => pixel(x, y),
                });
            }
        }
        ColorImage::new([ow, oh], pixels)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{codecs::gif::GifEncoder, Delay, Frame, Rgba, RgbaImage};

    fn frames(path: &Path, n: usize) -> Result<Vec<(ColorImage, Duration)>, String> {
        let mut v = vec![];
        play(path, 1920, &mut |i, d| {
            v.push((i, d));
            v.len() < n
        })?;
        Ok(v)
    }

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("reboy-fond-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir.join(name)
    }

    #[test]
    fn gif_loops_at_its_own_speed() {
        // Mauvaise extension exprès : c'est le contenu qui compte
        let path = temp("a.png");
        let mut e = GifEncoder::new(File::create(&path).unwrap());
        for (c, ms) in [([255, 0, 0, 255], 50), ([0, 0, 255, 255], 0)] {
            e.encode_frame(Frame::from_parts(RgbaImage::from_pixel(8, 6, Rgba(c)), 0, 0, Delay::from_numer_denom_ms(ms, 1))).unwrap();
        }
        drop(e);
        let f = frames(&path, 4).unwrap();
        assert_eq!(f.iter().map(|f| f.1.as_millis()).collect::<Vec<_>>(), [0, 50, 100, 50]);
        assert_eq!(f[0].0.resolution(), [8, 6]);
        assert!(f[2].0.pixels()[0].r() > 200 && f[3].0.pixels()[0].b() > 200);
        assert!(thumbnail(&path).is_some());
    }

    #[test]
    fn still_image_comes_once() {
        let path = temp("b.png");
        RgbaImage::new(4000, 10).save(&path).unwrap();
        let f = frames(&path, 5).unwrap();
        assert_eq!((f.len(), f[0].0.resolution()[0]), (1, 1920));
        assert!(frames(&temp("absent.gif"), 1).is_err());
    }

    #[cfg(windows)]
    #[test]
    fn windows_plays_videos() {
        let dir = Path::new(env!("CARGO_MANIFEST_DIR")).join("test-media");
        // Dix images par seconde, haut rouge et bas bleu, sur plus d'un tour
        let f = frames(&dir.join("fond.mp4"), 13).unwrap();
        assert_eq!(f.len(), 13);
        assert_eq!(f[0].0.resolution(), [256, 144]);
        assert_eq!(f[3].1.as_millis(), 100);
        for (img, _) in &f {
            let (top, bottom) = (img[(128, 20)], img[(128, 120)]);
            assert!(top.r() > 200 && top.b() < 60, "haut {top:?}");
            assert!(bottom.b() > 200 && bottom.r() < 60, "bas {bottom:?}");
        }
        // La même, filmée téléphone à l'envers
        let upside = frames(&dir.join("retourne.mp4"), 1).unwrap();
        eprintln!("à l'envers : haut {:?}, bas {:?}", upside[0].0[(128, 20)], upside[0].0[(128, 120)]);
        // La même, filmée téléphone tourné : le rouge doit être à gauche
        let f = frames(&dir.join("tourne.mp4"), 1).unwrap();
        eprintln!("tournée : {:?}, début {:?}, fin {:?}", f[0].0.resolution(), f[0].0[(10, 128)], f[0].0[(134, 128)]);
        assert!(upside[0].0[(128, 20)].b() > 200 && upside[0].0[(128, 120)].r() > 200);
        assert_eq!(f[0].0.resolution(), [144, 256]);
        assert!(f[0].0[(10, 128)].r() > 200 && f[0].0[(134, 128)].b() > 200);
        let small = thumbnail(&dir.join("fond.mp4")).unwrap();
        assert_eq!(small.resolution(), [256, 144]);
        std::fs::write(temp("faux.mp4"), b"pas une video").unwrap();
        assert!(frames(&temp("faux.mp4"), 1).is_err());
    }
}
