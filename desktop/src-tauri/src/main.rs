//! BeeSonic on the desktop: the server's own web player in a window, with the visualizer drawn natively over the cover.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
mod engine;
mod menu;
mod milkdrop;
#[cfg(feature = "probe")]
mod probe;
mod stage;
mod themes;

use anyhow::Context;
use engine::Message;
use stage::{Rect, Stage};
use std::{
    cell::RefCell,
    path::{Path, PathBuf},
    sync::{atomic::{AtomicBool, Ordering}, mpsc::Sender, Arc, Mutex},
};
use tauri::{ipc::{CapabilityBuilder, InvokeBody, Request}, Manager, State, WebviewWindow};
use url::Url;

thread_local! {
    /// Lives on the main thread, with its views.
    static STAGE: RefCell<Option<Stage>> = const { RefCell::new(None) };
}
struct App {
    inbox: Mutex<Sender<Message>>,
    milk: Arc<AtomicBool>,
    presets: PathBuf,
    /// Where the server's address is kept.
    kept: PathBuf,
}
impl App {
    fn send(&self, message: Message) {
        let _ = self.inbox.lock().unwrap().send(message);
    }
}

/// The server's address as it was typed: http when nothing is said, and only its address and path.
fn server(text: &str) -> Result<Url, String> {
    let text = text.trim();
    let text = if text.contains("://") { text.to_string() } else { format!("http://{text}") };
    let mut url = Url::parse(&text).map_err(|_| "This is not an address.".to_string())?;
    if !matches!(url.scheme(), "http" | "https") || url.host_str().is_none() {
        return Err("The address starts with http:// or https://.".into());
    }
    let _ = (url.set_username(""), url.set_password(None));
    url.set_query(None);
    url.set_fragment(None);
    Ok(url)
}
#[tauri::command]
fn open_server(window: WebviewWindow, app: State<App>, url: String) -> Result<(), String> {
    let url = server(&url)?;
    let kept = app.kept.parent().map_or(Ok(()), std::fs::create_dir_all).and_then(|_| std::fs::write(&app.kept, url.as_str()));
    if let Err(e) = kept {
        eprintln!("the address was not kept: {e}");
    }
    go(&window, url)
}
fn go(window: &WebviewWindow, url: Url) -> Result<(), String> {
    // This server's pages, and nobody else's, may use the visualizer. Nothing else of the app is open to them.
    let origin = url.origin().ascii_serialization();
    let mut rights = CapabilityBuilder::new(format!("player-{origin}")).local(false).remote(format!("{origin}/*")).window("main");
    for command in ["place", "sound", "song", "show", "list", "cover", "position", "options", "name", "caption"] {
        rights = rights.permission(format!("allow-viz-{command}"));
    }
    if cfg!(feature = "probe") {
        rights = rights.permission("allow-viz-report");
    }
    window.add_capability(rights).map_err(|e| e.to_string())?;
    window.navigate(url).map_err(|e| e.to_string())
}
/// Where the picture goes; none hides it.
#[tauri::command]
fn viz_place(window: WebviewWindow, app: State<App>, rect: Option<Rect>) -> Result<(), String> {
    let milk = app.milk.load(Ordering::Relaxed);
    window
        .run_on_main_thread(move || STAGE.with_borrow(|s| if let Some(s) = s { s.place(rect, milk) }))
        .map_err(|e| e.to_string())
}
/// Interleaved 16-bit stereo, each sample once.
#[tauri::command]
fn viz_sound(app: State<App>, request: Request) -> Result<(), String> {
    let rate = request.headers().get("rate").and_then(|v| v.to_str().ok()).and_then(|v| v.parse().ok()).unwrap_or(48000u32);
    let bytes = match request.body() {
        InvokeBody::Raw(bytes) => bytes.clone(),
        InvokeBody::Json(json) => serde_json::from_value(json.clone()).map_err(|e| e.to_string())?,
    };
    if !(8000..=192000).contains(&rate) || bytes.len() > 1 << 18 {
        return Err("not sound".into());
    }
    let pcm = bytes.chunks_exact(4).flatten_pair().collect();
    app.send(Message::Sound { rate, pcm });
    Ok(())
}
trait Pairs<'a> {
    fn flatten_pair(self) -> Box<dyn Iterator<Item = f32> + 'a>;
}
impl<'a, I: Iterator<Item = &'a [u8]> + 'a> Pairs<'a> for I {
    fn flatten_pair(self) -> Box<dyn Iterator<Item = f32> + 'a> {
        Box::new(self.flat_map(|b| [[b[0], b[1]], [b[2], b[3]]]).map(|s| i16::from_le_bytes(s) as f32 / 32768.))
    }
}
#[derive(serde::Deserialize)]
struct Song {
    title: String,
    artist: String,
    album: String,
    seconds: u64,
}
#[tauri::command]
fn viz_song(app: State<App>, song: Song) {
    let Song { title, artist, album, seconds } = song;
    app.send(Message::Song(Box::new(belviz::Track { title, artist, album, duration: Some(seconds), ..Default::default() })));
}
/// The song's picture: a PNG, JPEG or WebP file.
#[tauri::command]
fn viz_cover(app: State<App>, request: Request) -> Result<(), String> {
    let bytes = match request.body() {
        InvokeBody::Raw(bytes) => bytes.clone(),
        InvokeBody::Json(json) => serde_json::from_value(json.clone()).map_err(|e| e.to_string())?,
    };
    if bytes.len() > 8 << 20 {
        return Err("too large".into());
    }
    app.send(Message::Cover(bytes));
    Ok(())
}
#[tauri::command]
fn viz_position(app: State<App>, seconds: u64) {
    app.send(Message::Position(seconds));
}
#[derive(serde::Deserialize)]
struct Settings {
    height: f64,
    limit: bool,
    fps: bool,
}
#[tauri::command]
fn viz_options(window: WebviewWindow, app: State<App>, options: Settings) -> Result<(), String> {
    app.send(Message::Limit(options.limit));
    window
        .run_on_main_thread(move || STAGE.with_borrow_mut(|s| if let Some(s) = s { s.options(options.height, options.fps) }))
        .map_err(|e| e.to_string())
}
/// What the picture is called, written on it; empty takes it away.
#[tauri::command]
fn viz_name(window: WebviewWindow, text: String) -> Result<(), String> {
    let text: String = text.chars().take(200).collect();
    window
        .run_on_main_thread(move || STAGE.with_borrow(|s| if let Some(s) = s { s.name(&text) }))
        .map_err(|e| e.to_string())
}
/// The song's title and artist, and the time and temperature, kept on the picture; empty takes them away.
#[tauri::command]
fn viz_caption(window: WebviewWindow, title: String, artist: String, clock: String) -> Result<(), String> {
    let [title, artist, clock] = [title, artist, clock].map(|t| t.chars().take(200).collect::<String>());
    window
        .run_on_main_thread(move || STAGE.with_borrow(|s| if let Some(s) = s { s.caption(&title, &artist, &clock) }))
        .map_err(|e| e.to_string())
}
/// Shows a preset by its file name, without the ending.
#[tauri::command]
fn viz_show(app: State<App>, pack: String, name: String) -> Result<(), String> {
    if name.contains(['/', '\\']) || name.starts_with('.') {
        return Err("no such preset".into());
    }
    match pack.as_str() {
        "themes" => app.send(Message::Theme(name)),
        "milkdrop" | "milkdrop-full" => app.send(Message::Milk(app.presets.join(&pack).join(name + ".milk"))),
        _ => return Err("no such pack".into()),
    }
    app.milk.store(pack != "themes", Ordering::Relaxed);
    Ok(())
}
/// The presets of a pack: file names without the ending, and what to call them.
#[tauri::command]
fn viz_list(app: State<App>, pack: String) -> Result<Vec<Named>, String> {
    let ending = match pack.as_str() {
        "themes" => "belviz",
        "milkdrop" | "milkdrop-full" => "milk",
        _ => return Err("no such pack".into()),
    };
    let folder = app.presets.join(if pack == "themes" { "belviz" } else { &pack });
    let mut all: Vec<_> = names(&folder, ending)
        .into_iter()
        .map(|id| Named { title: menu::title(&folder.join(format!("{id}.{ending}"))).unwrap_or_else(|| id.clone()), id })
        .collect();
    all.sort_by_key(|n| n.title.to_lowercase());
    Ok(all)
}
#[derive(serde::Serialize)]
struct Named {
    id: String,
    title: String,
}
fn names(folder: &Path, ending: &str) -> Vec<String> {
    let files = std::fs::read_dir(folder).into_iter().flatten().flatten().map(|f| f.path());
    let mut names: Vec<_> = files
        .filter(|f| f.extension().is_some_and(|e| e == ending))
        .filter_map(|f| Some(f.file_stem()?.to_str()?.to_string()))
        .collect();
    names.sort_by_key(|n| n.to_lowercase());
    names
}
#[tauri::command]
fn viz_report(window: WebviewWindow, text: String) {
    #[cfg(feature = "probe")]
    probe::report(&window, text);
    #[cfg(not(feature = "probe"))]
    let _ = (window, text);
}

fn setup(app: &mut tauri::App) -> Result<(), Box<dyn std::error::Error>> {
    let mut page = include_str!("../desktop.js").to_string();
    #[cfg(feature = "probe")]
    page.push_str(include_str!("../probe.js"));
    let window = tauri::WebviewWindowBuilder::new(app, "main", Default::default())
        .title("BeeSonic")
        .inner_size(1280., 820.)
        .min_inner_size(480., 560.)
        .initialization_script(page)
        .build()?;
    let instance = wgpu::Instance::default();
    let (tx, rx) = std::sync::mpsc::channel();
    let gpu = std::sync::Arc::new(instance);
    let on_main = gpu.clone();
    // Runs at once: setup is already on the main thread.
    window.with_webview(move |view| {
        let made = unsafe { Stage::new(view.inner()) }.and_then(|stage| {
            let surface = themes::Themes::surface(&on_main, stage.metal())?;
            let canvas = milkdrop::Canvas::new(stage.gl())?;
            let size = stage.size();
            STAGE.set(Some(stage));
            Ok((surface, canvas, size))
        });
        let _ = tx.send(made);
    })?;
    let (surface, canvas, size) = rx.recv()??;
    // A build that is not packed reads the presets where the TV app keeps them.
    let packed = app.path().resource_dir()?.join("presets");
    let presets = if cfg!(debug_assertions) || !packed.is_dir() {
        std::env::current_exe()?.ancestors().map(|f| f.join("tv/app/src/main/assets")).find(|f| f.is_dir()).context("the presets are missing")?
    } else {
        packed
    };
    menu::set(app, &presets)?;
    let kept = app.path().app_config_dir()?.join("server.txt");
    let last = std::fs::read_to_string(&kept).ok().and_then(|s| server(&s).ok());
    let (inbox, messages) = std::sync::mpsc::channel();
    let milk = Arc::new(AtomicBool::new(false));
    let start = engine::Start {
        instance: Arc::into_inner(gpu).context("the graphics are in use")?,
        surface,
        canvas,
        size,
        milk: milk.clone(),
        theme: presets.join("belviz/boombox-neon.belviz"),
        cache: app.path().app_cache_dir()?.join("shaders"),
        report: {
            let window = window.clone();
            Box::new(move |text| {
                let _ = window.run_on_main_thread(move || STAGE.with_borrow(|s| if let Some(s) = s { s.label(&text) }));
            })
        },
    };
    std::thread::Builder::new().name("render".into()).spawn(move || {
        if let Err(e) = engine::run(start, messages) {
            eprintln!("visualizer: {e:#}");
        }
    })?;
    app.manage(App { inbox: Mutex::new(inbox), milk, presets, kept });
    if let Ok(url) = std::env::var("BEESONIC_URL") {
        go(&window, server(&url)?)?;
    } else if let Some(url) = last {
        go(&window, url)?;
    }
    Ok(())
}
fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![open_server, viz_place, viz_sound, viz_song, viz_show, viz_list, viz_cover, viz_position, viz_options, viz_name, viz_caption, viz_report])
        .setup(setup)
        .run(tauri::generate_context!())
        .expect("BeeSonic did not start");
}

#[cfg(test)]
mod tests {
    #[test]
    fn the_servers_address() {
        let open = |s| super::server(s).map(String::from);
        assert_eq!(open(" 192.168.1.10:4533 ").unwrap(), "http://192.168.1.10:4533/");
        assert_eq!(open("https://me:secret@music.example/bee?x=1#y").unwrap(), "https://music.example/bee");
        assert!(open("file:///etc/passwd").is_err());
        assert!(open("").is_err());
    }
}
