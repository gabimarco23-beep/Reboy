//! Contexte OpenGL pour un autre fil, qui partage les shaders de celui de la fenêtre.

use crate::libretro::GlLoader;
use std::ffi::{c_void, CStr};

const fn attribs(extra: [i32; 6]) -> [i32; 7] {
    [extra[0], extra[1], extra[2], extra[3], extra[4], extra[5], 0]
}

fn function(loader: &GlLoader, name: &CStr) -> Option<*const c_void> {
    Some(loader(name)).filter(|p| !p.is_null())
}

#[cfg(windows)]
mod system {
    use super::*;
    use windows_sys::Win32::Graphics::Gdi::{GetDC, HDC};
    use windows_sys::Win32::Graphics::OpenGL::{
        wglGetCurrentContext, wglGetCurrentDC, wglMakeCurrent, DescribePixelFormat, GetPixelFormat, SetPixelFormat, HGLRC, PIXELFORMATDESCRIPTOR,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{CreateWindowExW, WS_POPUP};

    /// Une fenêtre jamais montrée : le contexte a besoin d'une surface à lui.
    pub struct Shared {
        dc: HDC,
        context: HGLRC,
    }
    // Un contexte n'est actif que sur un fil à la fois : celui qui appelle `enter`
    unsafe impl Send for Shared {}

    pub fn shared(loader: &GlLoader) -> Option<Shared> {
        type Create = unsafe extern "system" fn(HDC, HGLRC, *const i32) -> HGLRC;
        unsafe {
            let (window, main) = (wglGetCurrentDC(), wglGetCurrentContext());
            if window.is_null() || main.is_null() {
                return None;
            }
            let create = std::mem::transmute::<*const c_void, Create>(function(loader, c"wglCreateContextAttribsARB")?);
            let class: Vec<u16> = "STATIC\0".encode_utf16().collect();
            let null = std::ptr::null_mut();
            let w = CreateWindowExW(0, class.as_ptr(), class.as_ptr(), WS_POPUP, 0, 0, 1, 1, null, null, null, std::ptr::null());
            let dc = GetDC(w);
            if w.is_null() || dc.is_null() {
                return None;
            }
            let format = GetPixelFormat(window);
            let mut d: PIXELFORMATDESCRIPTOR = std::mem::zeroed();
            DescribePixelFormat(window, format, size_of::<PIXELFORMATDESCRIPTOR>() as u32, &mut d);
            if SetPixelFormat(dc, format, &d) == 0 {
                return None;
            }
            // 4.3, profil « core »
            let a = attribs([0x2091, 4, 0x2092, 3, 0x9126, 1]);
            let context = create(dc, main, a.as_ptr());
            (!context.is_null()).then_some(Shared { dc, context })
        }
    }

    impl Shared {
        pub fn enter(&self) -> bool {
            unsafe { wglMakeCurrent(self.dc, self.context) != 0 }
        }
    }
}

#[cfg(not(windows))]
mod system {
    use super::*;
    use libloading::{Library, Symbol};

    pub struct Shared {
        lib: Library,
        display: *mut c_void,
        surface: usize,
        context: *mut c_void,
    }
    unsafe impl Send for Shared {}

    /// Sous Linux, seulement avec GLX (X11).
    pub fn shared(loader: &GlLoader) -> Option<Shared> {
        type Get = unsafe extern "C" fn() -> *mut c_void;
        type Query = unsafe extern "C" fn(*mut c_void, *mut c_void, i32, *mut i32) -> i32;
        type Choose = unsafe extern "C" fn(*mut c_void, i32, *const i32, *mut i32) -> *mut *mut c_void;
        type Pbuffer = unsafe extern "C" fn(*mut c_void, *mut c_void, *const i32) -> usize;
        type Create = unsafe extern "C" fn(*mut c_void, *mut c_void, *mut c_void, i32, *const i32) -> *mut c_void;
        unsafe {
            let lib = Library::new("libGL.so.1").ok()?;
            let get = |name: &[u8]| lib.get::<Get>(name).map(|f: Symbol<Get>| f()).ok().filter(|p| !p.is_null());
            let (main, display) = (get(b"glXGetCurrentContext")?, get(b"glXGetCurrentDisplay")?);
            let mut id = 0;
            lib.get::<Query>(b"glXQueryContext").ok()?(display, main, 0x8013, &mut id); // GLX_FBCONFIG_ID
            let mut n = 0;
            let found = lib.get::<Choose>(b"glXChooseFBConfig").ok()?(display, 0, [0x8013, id, 0].as_ptr(), &mut n);
            if found.is_null() || n < 1 {
                return None;
            }
            let config = *found;
            let surface = lib.get::<Pbuffer>(b"glXCreatePbuffer").ok()?(display, config, [0x8041, 1, 0x8040, 1, 0].as_ptr());
            let create = std::mem::transmute::<*const c_void, Create>(function(loader, c"glXCreateContextAttribsARB")?);
            let context = create(display, config, main, 1, attribs([0x2091, 4, 0x2092, 3, 0x9126, 1]).as_ptr());
            (!context.is_null()).then_some(Shared { lib, display, surface, context })
        }
    }

    impl Shared {
        pub fn enter(&self) -> bool {
            type Enter = unsafe extern "C" fn(*mut c_void, usize, usize, *mut c_void) -> i32;
            unsafe { self.lib.get::<Enter>(b"glXMakeContextCurrent").is_ok_and(|f| f(self.display, self.surface, self.surface, self.context) != 0) }
        }
    }
}

pub use system::shared;
