//! Two views over the web view, one for each engine. The mouse goes through them to the page.
use super::{Rect, Size};
use anyhow::{Context, Result};
use objc2::{define_class, msg_send, rc::Retained, MainThreadMarker, MainThreadOnly};
use objc2_app_kit::{NSColor, NSFont, NSTextField, NSView, NSWindowOrderingMode};
use objc2_foundation::{NSPoint, NSRect, NSSize, NSString};
use objc2_quartz_core::{kCAGravityResize, CAMetalLayer, CATransaction};
use raw_window_handle::{AppKitWindowHandle, RawWindowHandle};

define_class!(
    #[unsafe(super(NSView))]
    #[thread_kind = MainThreadOnly]
    #[name = "BeeSonicPicture"]
    struct Picture;
    impl Picture {
        #[unsafe(method(hitTest:))]
        fn hit_test(&self, _: NSPoint) -> *mut NSView {
            std::ptr::null_mut()
        }
    }
);
impl Picture {
    fn new(mtm: MainThreadMarker) -> Retained<Self> {
        unsafe { msg_send![Self::alloc(mtm), initWithFrame: NSRect::ZERO] }
    }
}

pub struct Stage {
    page: Retained<NSView>,
    metal: Retained<Picture>,
    layer: Retained<CAMetalLayer>,
    gl: Retained<Picture>,
    /// The frame rate, in a corner of the picture.
    text: Retained<NSTextField>,
    /// At the picture's bottom left, from the bottom up: the artist, the title, and what was just done. Empty ones are not shown.
    lines: [Retained<NSTextField>; 3],
    /// The time and temperature, at its top right.
    clock: Retained<NSTextField>,
    size: Size,
    /// The picture's height at most, and whether the frame rate is shown.
    height: f64,
    fps: bool,
}
impl Stage {
    /// On the main thread. `page` is the live web view.
    pub unsafe fn new(page: *mut std::ffi::c_void) -> Result<Self> {
        let mtm = MainThreadMarker::new().context("the stage needs the main thread")?;
        let page = Retained::retain(page.cast::<NSView>()).context("no web view")?;
        let content = page.superview().context("the web view is not in a window")?;
        let layer = CAMetalLayer::new();
        layer.setContentsGravity(kCAGravityResize);
        let metal = Picture::new(mtm);
        metal.setLayer(Some(&layer));
        metal.setWantsLayer(true);
        let gl = Picture::new(mtm);
        for view in [&metal, &gl] {
            view.setHidden(true);
            content.addSubview_positioned_relativeTo(view, NSWindowOrderingMode::Above, Some(&page));
        }
        let label = |size| {
            let text = NSTextField::labelWithString(&NSString::from_str(""), mtm);
            text.setTextColor(Some(&NSColor::whiteColor()));
            text.setBackgroundColor(Some(&NSColor::colorWithWhite_alpha(0., 0.6)));
            text.setDrawsBackground(true);
            text.setFont(Some(&NSFont::monospacedDigitSystemFontOfSize_weight(size, 0.)));
            text.setHidden(true);
            content.addSubview_positioned_relativeTo(&text, NSWindowOrderingMode::Above, None);
            text
        };
        let (text, lines, clock) = (label(12.), [label(15.), label(22.), label(14.)], label(18.));
        Ok(Self { page, metal, layer, gl, text, lines, clock, size: Size::default(), height: 1080., fps: false })
    }
    pub fn size(&self) -> Size {
        self.size.clone()
    }
    pub fn metal(&self) -> RawWindowHandle {
        RawWindowHandle::AppKit(AppKitWindowHandle::new(std::ptr::NonNull::from(&**self.metal).cast()))
    }
    pub fn gl(&self) -> RawWindowHandle {
        RawWindowHandle::AppKit(AppKitWindowHandle::new(std::ptr::NonNull::from(&**self.gl).cast()))
    }
    pub fn options(&mut self, height: f64, fps: bool) {
        (self.height, self.fps) = (height.clamp(90., 4320.), fps);
        let shown = !self.metal.isHidden() || !self.gl.isHidden();
        self.text.setHidden(!shown || !fps);
        if shown {
            self.measure(self.metal.frame());
        }
    }
    pub fn label(&self, text: &str) {
        if !self.fps {
            return;
        }
        self.text.setStringValue(&NSString::from_str(text));
        self.text.sizeToFit();
        self.corner();
    }
    /// What was just done, such as the new preset's name.
    pub fn name(&self, text: &str) {
        self.write(&[(2, text)]);
    }
    pub fn caption(&self, title: &str, artist: &str, clock: &str) {
        self.clock.setStringValue(&NSString::from_str(clock));
        self.clock.sizeToFit();
        self.clock.setHidden(clock.is_empty() || (self.metal.isHidden() && self.gl.isHidden()));
        self.write(&[(0, artist), (1, title)]);
    }
    fn write(&self, texts: &[(usize, &str)]) {
        let hidden = self.metal.isHidden() && self.gl.isHidden();
        for &(at, text) in texts {
            self.lines[at].setStringValue(&NSString::from_str(text));
            self.lines[at].setHidden(hidden || text.is_empty());
        }
        self.corner();
    }
    /// The labels' places: the frame rate at the picture's top left, the clock at its top right, the lines at its bottom left.
    fn corner(&self) {
        let (picture, text) = (self.metal.frame(), self.text.frame());
        let flipped = unsafe { self.metal.superview() }.is_some_and(|v| v.isFlipped());
        let y = if flipped { picture.origin.y + 8. } else { picture.origin.y + picture.size.height - text.size.height - 8. };
        self.text.setFrameOrigin(NSPoint::new(picture.origin.x + 8., y));
        let clock = self.clock.frame().size;
        let y = if flipped { picture.origin.y + 8. } else { picture.origin.y + picture.size.height - clock.height - 8. };
        self.clock.setFrameOrigin(NSPoint::new(picture.origin.x + picture.size.width - clock.width - 12., y));
        let mut above = 12.;
        for line in self.lines.iter().filter(|l| !l.stringValue().is_empty()) {
            line.sizeToFit();
            let mut size = line.frame().size;
            size.width = size.width.min((picture.size.width - 24.).max(0.));
            let y = if flipped { picture.origin.y + picture.size.height - size.height - above } else { picture.origin.y + above };
            line.setFrame(NSRect::new(NSPoint::new(picture.origin.x + 12., y), size));
            above += size.height + 4.;
        }
    }
    /// How many pixels are drawn for a picture of this size.
    fn measure(&self, frame: NSRect) {
        let scale = self.metal.window().map_or(1., |w| w.backingScaleFactor());
        let scale = scale.min(self.height / frame.size.height.max(1.));
        *self.size.lock().unwrap() = [(frame.size.width * scale).round().max(1.) as u32, (frame.size.height * scale).round().max(1.) as u32];
    }
    /// Shows the view of one engine at `rect`, or none.
    pub fn place(&self, rect: Option<Rect>, milk: bool) {
        let place = rect.filter(|r| r.width >= 2. && r.height >= 2.);
        CATransaction::begin();
        CATransaction::setDisableActions(true);
        if let (Some(r), Some(window), Some(parent)) = (place, self.metal.window(), unsafe { self.metal.superview() }) {
            // WebKit insets the page below the title bar inside its own view.
            let full = self.page.bounds().size.height;
            let top = r.y + full - r.page;
            let y = if self.page.isFlipped() { top } else { full - top - r.height };
            let frame = NSRect::new(NSPoint::new(r.x, y), NSSize::new(r.width, r.height));
            let frame = self.page.convertRect_toView(frame, Some(&parent));
            let scale = window.backingScaleFactor();
            self.layer.setContentsScale(scale);
            self.metal.setFrame(frame);
            self.gl.setFrame(frame);
            self.measure(frame);
            self.corner();
        } else {
            *self.size.lock().unwrap() = [0; 2];
        }
        self.metal.setHidden(place.is_none() || milk);
        self.gl.setHidden(place.is_none() || !milk);
        self.text.setHidden(place.is_none() || !self.fps);
        for line in self.lines.iter().chain([&self.clock]) {
            line.setHidden(place.is_none() || line.stringValue().is_empty());
        }
        CATransaction::commit();
    }
}
