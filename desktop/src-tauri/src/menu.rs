//! The menu bar: every preset by name, because the page cannot draw a list over the picture.
use crate::{names, App};
use anyhow::Result;
use std::path::Path;
use tauri::{
    menu::{Menu, MenuItem, PredefinedMenuItem, Submenu},
    Manager,
};

pub fn set(app: &tauri::App, presets: &Path) -> Result<()> {
    let menu = Menu::default(app.handle())?;
    let item = |id: &str, text: &str, keys: Option<&str>| MenuItem::with_id(app, id, text, true, keys);
    let viz = Submenu::with_items(app, "Visualizer", true, &[
        &item("viz:toggle", "Show or Hide", Some("CmdOrCtrl+Shift+V"))?,
        &item("viz:fill", "Fill the Window", Some("CmdOrCtrl+Shift+F"))?,
        &PredefinedMenuItem::separator(app)?,
        &item("viz:next", "Next Preset", Some("CmdOrCtrl+Shift+Right"))?,
        &item("viz:back", "Previous Preset", Some("CmdOrCtrl+Shift+Left"))?,
        &item("viz:random", "Random Preset", Some("CmdOrCtrl+Shift+R"))?,
        &PredefinedMenuItem::separator(app)?,
    ])?;
    for (pack, folder, ending, text) in [
        ("themes", "belviz", "belviz", "BelViz Themes"),
        ("milkdrop", "milkdrop", "milk", "MilkDrop Classic"),
        ("milkdrop-full", "milkdrop-full", "milk", "MilkDrop Full"),
    ] {
        let list = Submenu::new(app, text, true)?;
        for name in names(&presets.join(folder), ending) {
            let title = if pack == "themes" { title(&presets.join(folder).join(format!("{name}.belviz"))) } else { None };
            // One & would underline the next letter on Windows.
            let text = title.unwrap_or_else(|| name.clone()).replace('&', "&&");
            list.append(&item(&format!("preset:{pack}/{name}"), &text, None)?)?;
        }
        viz.append(&list)?;
    }
    menu.append(&viz)?;
    menu.append(&Submenu::with_items(app, "Server", true, &[&item("server", "Change Server…", None)?])?)?;
    app.set_menu(menu)?;
    app.on_menu_event(|app, event| {
        let Some(window) = app.get_webview_window("main") else { return };
        let id = event.id().as_ref();
        let done = if id == "server" {
            let mut start = tauri::Url::parse(if cfg!(windows) { "http://tauri.localhost/index.html" } else { "tauri://localhost/index.html" }).unwrap();
            if let Ok(now) = std::fs::read_to_string(&app.state::<App>().kept) {
                start.query_pairs_mut().append_pair("server", &now);
            }
            window.navigate(start)
        } else if id.starts_with("viz:") || id.starts_with("preset:") {
            // The start page and the sign-in page have no player; a server from before 22 December 2026 no visualizer.
            window.eval(format!(
                "window.BeeSonicViz ? BeeSonicViz.menu({}) : document.querySelector('#player') && alert('The visualizer needs a newer BeeSonic server.')",
                serde_json::json!(id)
            ))
        } else {
            return;
        };
        if let Err(e) = done {
            eprintln!("menu: {e}");
        }
    });
    Ok(())
}
/// The name a theme gives itself.
pub fn title(file: &Path) -> Option<String> {
    let text = std::fs::read_to_string(file).ok()?;
    let line = text.lines().find_map(|l| l.strip_prefix("name = \""))?;
    Some(line.trim_end().strip_suffix('"')?.to_string())
}
