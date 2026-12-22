//! What the self-test page asks for. Only built with `--features probe`.
use tauri::WebviewWindow;

pub fn report(window: &WebviewWindow, text: String) {
    println!("page: {text}");
    let words: Vec<_> = text.split(' ').collect();
    match words[..] {
        ["done"] => std::process::exit(0),
        ["resize", w, h] => {
            let _ = window.set_size(tauri::LogicalSize::new(w.parse::<f64>().unwrap_or(900.), h.parse::<f64>().unwrap_or(700.)));
        }
        #[cfg(target_os = "macos")]
        ["shot", name] => {
            let folder = std::env::var("BEESONIC_SHOTS").unwrap_or_else(|_| ".".into());
            let file = format!("{folder}/{name}.png");
            let target = window.clone();
            let _ = window.run_on_main_thread(move || {
                let w: &objc2_app_kit::NSWindow = unsafe { &*target.ns_window().unwrap().cast() };
                let id = w.windowNumber();
                std::thread::spawn(move || {
                    let done = std::process::Command::new("screencapture").args(["-x", "-o", &format!("-l{id}"), &file]).status();
                    println!("shot {file}: {done:?}");
                });
            });
        }
        _ => {}
    }
}
