//! projectM on its view, through its C API. The settings are those of the TV (tv/native/viz.cpp).
use anyhow::{anyhow, Context as _, Result};
use glutin::{
    config::ConfigTemplateBuilder,
    context::{ContextApi, ContextAttributesBuilder, GlProfile, NotCurrentContext, PossiblyCurrentContext, Version},
    display::{Display, DisplayApiPreference},
    prelude::*,
    surface::{Surface, SurfaceAttributesBuilder, SwapInterval, WindowSurface},
};
use raw_window_handle::RawWindowHandle;
use std::{
    ffi::{c_char, c_int, c_uint, c_void, CStr, CString},
    num::NonZeroU32,
};

#[repr(C)]
struct Instance(c_void);
type Failed = extern "C" fn(*const c_char, *const c_char, *mut c_void);
extern "C" {
    fn projectm_create() -> *mut Instance;
    fn projectm_destroy(p: *mut Instance);
    fn projectm_set_window_size(p: *mut Instance, w: usize, h: usize);
    fn projectm_set_mesh_size(p: *mut Instance, w: usize, h: usize);
    fn projectm_set_fps(p: *mut Instance, fps: i32);
    fn projectm_set_aspect_correction(p: *mut Instance, on: bool);
    fn projectm_set_preset_locked(p: *mut Instance, on: bool);
    fn projectm_set_hard_cut_enabled(p: *mut Instance, on: bool);
    fn projectm_set_soft_cut_duration(p: *mut Instance, seconds: f64);
    fn projectm_set_preset_duration(p: *mut Instance, seconds: f64);
    fn projectm_set_preset_switch_failed_event_callback(p: *mut Instance, f: Failed, data: *mut c_void);
    fn projectm_opengl_render_frame(p: *mut Instance);
    fn projectm_pcm_add_float(p: *mut Instance, pcm: *const f32, frames: c_uint, channels: c_int);
    fn projectm_load_preset_data(p: *mut Instance, data: *const c_char, smooth: bool);
}
const STEREO: c_int = 2;

extern "C" fn failed(_: *const c_char, message: *const c_char, data: *mut c_void) {
    // SAFETY: `data` is the box in `Milkdrop::why`, which outlives projectM.
    let why = unsafe { &mut *data.cast::<Option<String>>() };
    *why = Some(if message.is_null() { String::new() } else { unsafe { CStr::from_ptr(message) }.to_string_lossy().into_owned() });
}

/// The OpenGL side, made on the main thread, then used only on the render thread.
pub struct Canvas {
    context: NotCurrentContext,
    surface: Surface<WindowSurface>,
}
// SAFETY: moved once, before first use; nothing of it stays on the main thread.
unsafe impl Send for Canvas {}
impl Canvas {
    pub fn new(window: RawWindowHandle) -> Result<Self> {
        #[cfg(target_os = "macos")]
        let (display, preference) = (raw_window_handle::AppKitDisplayHandle::new().into(), DisplayApiPreference::Cgl);
        unsafe {
            let display = Display::new(display, preference)?;
            let wanted = ConfigTemplateBuilder::new().compatible_with_native_window(window).with_depth_size(0).build();
            let config = display.find_configs(wanted)?.next().context("no OpenGL screen format")?;
            let attributes = ContextAttributesBuilder::new()
                .with_profile(GlProfile::Core)
                .with_context_api(ContextApi::OpenGl(Some(Version::new(3, 3))))
                .build(Some(window));
            let context = display.create_context(&config, &attributes)?;
            let one = NonZeroU32::MIN;
            let surface = display.create_window_surface(&config, &SurfaceAttributesBuilder::<WindowSurface>::new().build(window, one, one))?;
            Ok(Self { context, surface })
        }
    }
}

pub struct Milkdrop {
    pm: *mut Instance,
    why: Box<Option<String>>,
    context: PossiblyCurrentContext,
    surface: Surface<WindowSurface>,
    size: [u32; 2],
}
impl Milkdrop {
    /// On the render thread, whose OpenGL context it becomes.
    pub fn new(canvas: Canvas) -> Result<Self> {
        let context = canvas.context.make_current(&canvas.surface)?;
        let _ = canvas.surface.set_swap_interval(&context, SwapInterval::Wait(NonZeroU32::MIN));
        let mut why = Box::new(None);
        let pm = unsafe { projectm_create() };
        if pm.is_null() {
            return Err(anyhow!("projectM did not start"));
        }
        unsafe {
            projectm_set_mesh_size(pm, 48, 36);
            projectm_set_fps(pm, 60);
            projectm_set_aspect_correction(pm, true);
            projectm_set_preset_locked(pm, true);
            projectm_set_hard_cut_enabled(pm, false);
            projectm_set_soft_cut_duration(pm, 0.);
            projectm_set_preset_duration(pm, 86400.);
            projectm_set_preset_switch_failed_event_callback(pm, failed, (&mut *why as *mut Option<String>).cast());
        }
        Ok(Self { pm, why, context, surface: canvas.surface, size: [0; 2] })
    }
    pub fn load(&mut self, text: &str) -> Result<()> {
        *self.why = None;
        let text = CString::new(text.replace('\0', ""))?;
        unsafe { projectm_load_preset_data(self.pm, text.as_ptr(), false) };
        match self.why.take() {
            Some(why) => Err(anyhow!("preset refused: {why}")),
            None => Ok(()),
        }
    }
    pub fn push(&mut self, pcm: &[f32]) {
        unsafe { projectm_pcm_add_float(self.pm, pcm.as_ptr(), (pcm.len() / 2) as c_uint, STEREO) };
    }
    pub fn draw(&mut self, size: [u32; 2]) -> Result<()> {
        if self.size != size {
            self.size = size;
            let [w, h] = size.map(|n| NonZeroU32::new(n).unwrap_or(NonZeroU32::MIN));
            self.surface.resize(&self.context, w, h);
            #[cfg(target_os = "macos")]
            backing(&self.context, size);
            unsafe { projectm_set_window_size(self.pm, size[0] as usize, size[1] as usize) };
        }
        unsafe { projectm_opengl_render_frame(self.pm) };
        self.surface.swap_buffers(&self.context)?;
        Ok(())
    }
}
/// Draws at this size whatever the view's is; the screen stretches it.
#[cfg(target_os = "macos")]
fn backing(context: &PossiblyCurrentContext, size: [u32; 2]) {
    use glutin::context::{AsRawContext, RawContext};
    #[link(name = "OpenGL", kind = "framework")]
    extern "C" {
        fn CGLSetParameter(context: *const c_void, what: c_int, value: *const c_int) -> c_int;
        fn CGLEnable(context: *const c_void, what: c_int) -> c_int;
    }
    const SIZE: c_int = 304; // kCGLCPSurfaceBackingSize
    const SIZED: c_int = 305; // kCGLCESurfaceBackingSize
    let RawContext::Cgl(raw) = context.raw_context();
    // glutin's is the NSOpenGLContext around the one these take.
    let raw: *mut c_void = unsafe { objc2::msg_send![raw.cast::<objc2::runtime::AnyObject>(), CGLContextObj] };
    let size = size.map(|n| n as c_int);
    unsafe {
        CGLSetParameter(raw, SIZE, size.as_ptr());
        CGLEnable(raw, SIZED);
    }
}
impl Drop for Milkdrop {
    fn drop(&mut self) {
        unsafe { projectm_destroy(self.pm) };
    }
}
