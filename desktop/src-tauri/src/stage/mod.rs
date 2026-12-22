//! The native views the engines draw on, on top of the web page.
#[cfg(target_os = "macos")]
mod macos;
#[cfg(target_os = "macos")]
pub use macos::Stage;

use std::sync::{Arc, Mutex};

/// A place on the page, in CSS pixels from its top left. `page` is the page's visible height.
#[derive(Clone, Copy, Debug, serde::Deserialize)]
pub struct Rect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
    pub page: f64,
}
/// The view's size in the screen's pixels, shared with the render thread; zero while hidden.
pub type Size = Arc<Mutex<[u32; 2]>>;
