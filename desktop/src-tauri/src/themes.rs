//! BelViz on its view.
use anyhow::{Context, Result};
use belviz::{playlist::{Options, Playlist}, Track};
use raw_window_handle::RawWindowHandle;
use std::{path::Path, sync::Arc};

pub struct Themes {
    list: Playlist,
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
    device: Arc<wgpu::Device>,
    queue: wgpu::Queue,
}
impl Themes {
    /// The surface has to be made on the main thread on a Mac.
    pub fn surface(instance: &wgpu::Instance, window: RawWindowHandle) -> Result<wgpu::Surface<'static>> {
        #[cfg(target_os = "macos")]
        let raw_display_handle = raw_window_handle::AppKitDisplayHandle::new().into();
        // SAFETY: the stage keeps its views for as long as the app runs.
        Ok(unsafe {
            instance.create_surface_unsafe(wgpu::SurfaceTargetUnsafe::RawHandle { raw_display_handle, raw_window_handle: window })?
        })
    }
    pub fn new(instance: &wgpu::Instance, surface: wgpu::Surface<'static>, preset: &Path, cache: &Path) -> Result<Self> {
        let adapter = pollster::block_on(instance.request_adapter(&wgpu::RequestAdapterOptions {
            compatible_surface: Some(&surface),
            ..Default::default()
        }))
        .context("no graphics BelViz can use")?;
        let (device, queue) = pollster::block_on(adapter.request_device(
            &wgpu::DeviceDescriptor {
                required_limits: adapter.limits(),
                required_features: belviz::fast_features(&adapter),
                ..Default::default()
            },
            None,
        ))?;
        let mut config = surface.get_default_config(&adapter, 16, 16).context("no surface format")?;
        if let Some(format) = surface.get_capabilities(&adapter).formats.iter().find(|f| f.is_srgb()) {
            config.format = *format;
        }
        config.present_mode = wgpu::PresentMode::Fifo;
        let device = Arc::new(device);
        belviz::shader_cache::open(&adapter, &device, cache);
        let list = Playlist::open(preset, device.clone(), config.format, Options::default())?;
        Ok(Self { list, surface, config, device, queue })
    }
    pub fn title(&self) -> String {
        self.list.title()
    }
    pub fn set_track(&mut self, track: Track) {
        self.list.set_track(track);
    }
    pub fn set_position(&mut self, seconds: u64) {
        self.list.set_track_position(seconds);
    }
    pub fn show(&mut self, file: &str, time: f32) {
        let at = self.list.files().iter().position(|f| f.file_stem().is_some_and(|s| s == file));
        if let Some(at) = at {
            self.list.go_to(at, time);
        }
    }
    /// Draws a picture and waits for the screen. False when there was nothing to draw on.
    pub fn draw(&mut self, size: [u32; 2], time: f32, frame: &belviz::sound::Frame) -> Result<bool> {
        if [self.config.width, self.config.height] != size {
            [self.config.width, self.config.height] = size;
            self.surface.configure(&self.device, &self.config);
        }
        let target = match self.surface.get_current_texture() {
            Ok(t) => t,
            Err(wgpu::SurfaceError::OutOfMemory) => anyhow::bail!("out of memory"),
            Err(wgpu::SurfaceError::Timeout) => return Ok(false),
            Err(_) => {
                self.surface.configure(&self.device, &self.config);
                return Ok(false);
            }
        };
        let view = target.texture.create_view(&Default::default());
        self.list.draw(&self.device, &self.queue, &view, size, time, frame);
        target.present();
        for message in self.list.take_messages() {
            eprintln!("belviz: {message}");
        }
        Ok(true)
    }
}
