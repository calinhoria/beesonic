//! The JNI bridge of com.beesonic.tv.viz.Belviz. One [`Engine`] for each surface, used only on the view's drawing
//! thread. The app plays the music; this only gets samples and draws.
use anyhow::{Context, Result};
use belviz::{
    playlist::{Options, Playlist},
    sound::Sound,
    Track,
};
use jni::{
    objects::{JByteArray, JClass, JFloatArray, JObject, JString},
    sys::{jboolean, jint, jlong, jstring},
    JNIEnv,
};
use raw_window_handle::{AndroidDisplayHandle, AndroidNdkWindowHandle};
use std::{
    ffi::{c_char, c_int, c_void, CString},
    panic::{catch_unwind, AssertUnwindSafe},
    ptr::NonNull,
    sync::{Arc, Once},
    time::Instant,
};

#[link(name = "android")]
extern "C" {
    fn ANativeWindow_fromSurface(env: *mut c_void, surface: *mut c_void) -> *mut c_void;
    fn ANativeWindow_release(window: *mut c_void);
}
#[link(name = "log")]
extern "C" {
    fn __android_log_write(level: c_int, tag: *const c_char, text: *const c_char) -> c_int;
}
const WARN: c_int = 5;
const INFO: c_int = 4;
fn log(level: c_int, text: &str) {
    let text = CString::new(text.replace('\0', " ")).unwrap_or_default();
    unsafe { __android_log_write(level, c"BeeSonicBelviz".as_ptr(), text.as_ptr()) };
}

/// Keeps the native window until everything drawn on it is gone.
struct Window(NonNull<c_void>);
impl Drop for Window {
    fn drop(&mut self) {
        unsafe { ANativeWindow_release(self.0.as_ptr()) }
    }
}
struct Engine {
    list: Playlist,
    sound: Sound,
    /// What it draws on; none while it waits for the next one.
    screen: Option<Screen>,
    instance: wgpu::Instance,
    config: wgpu::SurfaceConfiguration,
    device: Arc<wgpu::Device>,
    queue: wgpu::Queue,
    start: Instant,
    /// What the engine draws into, copied onto the screen's buffer in one step afterwards. Drawn
    /// straight into the screen's buffer, the MilkDrop presets came out empty on a Mali-G31.
    canvas: Option<(wgpu::Texture, wgpu::TextureView)>,
    /// Something went wrong inside: nothing more is drawn.
    dead: bool,
}
/// Dropped from the top: the surface before its window.
struct Screen {
    surface: wgpu::Surface<'static>,
    _window: Window,
}
impl Screen {
    fn new(instance: &wgpu::Instance, window: Window) -> Result<Self> {
        let surface = unsafe {
            instance.create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle {
                raw_display_handle: AndroidDisplayHandle::new().into(),
                raw_window_handle: AndroidNdkWindowHandle::new(window.0).into(),
            })?
        };
        Ok(Self {
            surface,
            _window: window,
        })
    }
}
impl Engine {
    fn new(window: Window, preset: &str, size: [u32; 2], gles: bool) -> Result<Self> {
        let backends = if gles {
            wgpu::Backends::GL
        } else {
            wgpu::Backends::VULKAN | wgpu::Backends::GL
        };
        let instance = wgpu::Instance::new(wgpu::InstanceDescriptor {
            backends,
            ..Default::default()
        });
        let screen = Screen::new(&instance, window)?;
        let surface = &screen.surface;
        let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
            compatible_surface: Some(surface),
            ..Default::default()
        }))
        .context("no graphics the engine can use")?;
        // What this chip has, not what a desktop has.
        let (device, queue) = pollster::block_on(adapter.request_device(
            &wgpu::DeviceDescriptor {
                required_limits: adapter.limits(),
                required_features: belviz::fast_features(&adapter),
                ..Default::default()
            },
            None,
        ))?;
        let mut config = surface
            .get_default_config(&adapter, size[0].max(1), size[1].max(1))
            .context("no surface format")?;
        let formats = surface.get_capabilities(&adapter).formats;
        if let Some(format) = formats.iter().find(|f| f.is_srgb()) {
            config.format = *format;
        }
        config.present_mode = wgpu::PresentMode::Fifo;
        // The frames are copied onto the screen's buffer, when it takes copies.
        if surface.get_capabilities(&adapter).usages.contains(wgpu::TextureUsages::COPY_DST) {
            config.usage |= wgpu::TextureUsages::COPY_DST;
        }
        surface.configure(&device, &config);
        let info = adapter.get_info();
        log(
            INFO,
            &format!(
                "{} over {:?}, {:?}, {}x{}",
                info.name, info.backend, config.format, config.width, config.height
            ),
        );
        let device = Arc::new(device);
        // Beside the presets, whose folder is made again with every version of the app.
        if let Some(files) = std::path::Path::new(preset).ancestors().nth(3) {
            belviz::shader_cache::open(&adapter, &device, &files.join("belviz-shaders"));
        }
        let list = Playlist::open(preset, device.clone(), config.format, Options::default())?;
        log(
            INFO,
            &format!("{} loaded in {} ms", list.title(), list.load_time()),
        );
        Ok(Self {
            list,
            sound: Sound::new(48000),
            screen: Some(screen),
            instance,
            config,
            device,
            queue,
            start: Instant::now(),
            canvas: None,
            dead: false,
        })
    }
    /// Stops drawing on its window; the preset stays loaded.
    fn detach(&mut self) {
        self.device.poll(wgpu::Maintain::Wait);
        self.screen = None;
    }
    /// Goes on drawing, on another window.
    fn attach(&mut self, window: Window, size: [u32; 2]) -> Result<()> {
        let screen = Screen::new(&self.instance, window)?;
        [self.config.width, self.config.height] = size;
        screen.surface.configure(&self.device, &self.config);
        self.screen = Some(screen);
        Ok(())
    }
    fn render(&mut self) -> Result<bool> {
        let Some(Screen { surface, .. }) = &self.screen else {
            return Ok(false);
        };
        let before = self.list.index();
        let frame = match surface.get_current_texture() {
            Ok(frame) => frame,
            Err(wgpu::SurfaceError::Timeout) => return Ok(false),
            Err(wgpu::SurfaceError::OutOfMemory) => anyhow::bail!("out of memory"),
            Err(_) => {
                surface.configure(&self.device, &self.config);
                return Ok(false);
            }
        };
        let size = [self.config.width, self.config.height];
        let copied = self.config.usage.contains(wgpu::TextureUsages::COPY_DST);
        if copied && self.canvas.as_ref().map_or(true, |(t, _)| [t.width(), t.height()] != size) {
            let texture = self.device.create_texture(&wgpu::TextureDescriptor {
                label: Some("Canvas"),
                size: wgpu::Extent3d { width: size[0], height: size[1], depth_or_array_layers: 1 },
                mip_level_count: 1,
                sample_count: 1,
                dimension: wgpu::TextureDimension::D2,
                format: self.config.format,
                usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
                view_formats: &[],
            });
            let view = texture.create_view(&Default::default());
            self.canvas = Some((texture, view));
        }
        let direct = frame.texture.create_view(&Default::default());
        let view = match &self.canvas {
            Some((_, view)) if copied => view,
            _ => &direct,
        };
        let time = self.start.elapsed().as_secs_f32();
        self.list.draw(&self.device, &self.queue, view, size, time, self.sound.frame(time));
        if let (true, Some((canvas, _))) = (copied, &self.canvas) {
            let mut enc = self.device.create_command_encoder(&Default::default());
            enc.copy_texture_to_texture(
                canvas.as_image_copy(),
                frame.texture.as_image_copy(),
                wgpu::Extent3d { width: size[0], height: size[1], depth_or_array_layers: 1 },
            );
            self.queue.submit([enc.finish()]);
        }
        frame.present();
        if self.list.index() != before {
            let (title, took) = (self.list.title(), self.list.load_time());
            log(INFO, &format!("{title} loaded in {took} ms"));
        }
        for message in self.list.take_messages() {
            log(WARN, &message);
        }
        Ok(true)
    }
    fn name(&self, index: usize) -> &str {
        self.list.files()[index]
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or_default()
    }
}

/// A fault in the engine must not take the player down with it.
fn guarded<T>(fallback: T, work: impl FnOnce() -> Result<T>) -> T {
    match catch_unwind(AssertUnwindSafe(work)) {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => {
            log(WARN, &format!("{e:#}"));
            fallback
        }
        Err(_) => fallback,
    }
}
fn on<T>(handle: jlong, fallback: T, work: impl FnOnce(&mut Engine) -> Result<T>) -> T {
    let Some(engine) = (unsafe { (handle as *mut Engine).as_mut() }) else {
        return fallback;
    };
    if engine.dead {
        return fallback;
    }
    match catch_unwind(AssertUnwindSafe(|| work(engine))) {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => {
            log(WARN, &format!("{e:#}"));
            engine.dead = true;
            fallback
        }
        Err(_) => {
            engine.dead = true;
            fallback
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeCreate(
    mut env: JNIEnv,
    _: JClass,
    surface: JObject,
    preset: JString,
    width: jint,
    height: jint,
    gles: jboolean,
) -> jlong {
    static HOOK: Once = Once::new();
    HOOK.call_once(|| std::panic::set_hook(Box::new(|info| log(WARN, &info.to_string()))));
    guarded(0, || {
        let preset: String = env.get_string(&preset)?.into();
        let window = unsafe {
            ANativeWindow_fromSurface(env.get_raw() as *mut c_void, surface.as_raw() as *mut c_void)
        };
        let window = Window(NonNull::new(window).context("the surface is gone")?);
        let size = [width.max(1) as u32, height.max(1) as u32];
        Ok(Box::into_raw(Box::new(Engine::new(window, &preset, size, gles != 0)?)) as jlong)
    })
}
/// Leaves its surface, with the preset still loaded, for `nativeAttach` later.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeDetach(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
) -> jboolean {
    on(handle, 0, |e| {
        e.detach();
        Ok(1)
    })
}
/// Draws on this surface from now on. False when it cannot: make a new engine then.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeAttach(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    surface: JObject,
    width: jint,
    height: jint,
) -> jboolean {
    on(handle, 0, |e| {
        let window = unsafe {
            ANativeWindow_fromSurface(env.get_raw() as *mut c_void, surface.as_raw() as *mut c_void)
        };
        let window = Window(NonNull::new(window).context("the surface is gone")?);
        e.attach(window, [width.max(1) as u32, height.max(1) as u32])?;
        Ok(1)
    })
}
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeDestroy(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
) {
    if handle != 0 {
        guarded((), || {
            let engine = unsafe { Box::from_raw(handle as *mut Engine) };
            belviz::shader_cache::close(&engine.device);
            drop(engine);
            Ok(())
        });
    }
}
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeResize(
    _: JNIEnv,
    _: JClass,
    handle: jlong,
    width: jint,
    height: jint,
) {
    on(handle, (), |e| {
        let size = [width.max(1) as u32, height.max(1) as u32];
        if size != [e.config.width, e.config.height] {
            [e.config.width, e.config.height] = size;
            if let Some(screen) = &e.screen {
                screen.surface.configure(&e.device, &e.config);
            }
        }
        Ok(())
    })
}
/// Draws one picture from the newest `frames` of the sound (LRLR); none is silence. Waits for the screen. False when
/// nothing could be drawn.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeRender(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
    pcm: JFloatArray,
    frames: jint,
    rate: jint,
    seconds: jint,
    playing: jboolean,
) -> jboolean {
    on(handle, 0, |e| {
        let mut block = [0f32; 2 * 2048];
        let count = (frames.max(0) as usize * 2).min(block.len());
        if count > 0 {
            env.get_float_array_region(&pcm, 0, &mut block[..count])?;
        }
        e.sound.set_rate(rate.max(1) as u32);
        // The app hands over a window of the sound each time, not only what is new in it.
        e.sound.clear();
        e.sound.push(&block[..count], 2);
        e.list.set_track_position(seconds.max(0) as u64);
        e.list.set_playing(playing != 0);
        Ok(e.render()? as jboolean)
    })
}
/// Changes to the preset with this file name, without its extension. It comes once it is loaded.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeShow(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    name: JString,
) -> jboolean {
    on(handle, 0, |e| {
        let name: String = env.get_string(&name)?.into();
        let Some(index) = (0..e.list.files().len()).find(|&i| e.name(i) == name) else {
            return Ok(0);
        };
        let time = e.start.elapsed().as_secs_f32();
        Ok(e.list.go_to(index, time) as jboolean)
    })
}
/// File name of the preset on the screen, without its extension.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeShowing(
    env: JNIEnv,
    _: JClass,
    handle: jlong,
) -> jstring {
    on(handle, std::ptr::null_mut(), |e| {
        Ok(env.new_string(e.name(e.list.index()))?.into_raw())
    })
}
/// The song playing. `cover` is a JPEG or PNG file, or null.
#[no_mangle]
pub extern "system" fn Java_com_beesonic_tv_viz_Belviz_nativeSong(
    mut env: JNIEnv,
    _: JClass,
    handle: jlong,
    title: JString,
    artist: JString,
    album: JString,
    seconds: jint,
    cover: JByteArray,
) {
    on(handle, (), |e| {
        let mut track = Track {
            title: env.get_string(&title)?.into(),
            artist: env.get_string(&artist)?.into(),
            album: env.get_string(&album)?.into(),
            duration: (seconds > 0).then_some(seconds as u64),
            ..Default::default()
        };
        if !cover.is_null() {
            let bytes = env.convert_byte_array(&cover)?;
            if let Err(e) = track.set_cover(&bytes) {
                log(WARN, &format!("cover: {e:#}"));
            }
        }
        e.list.set_track(track);
        Ok(())
    })
}
