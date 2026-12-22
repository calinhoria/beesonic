//! Two views over the web view, one for each engine. The mouse goes through them to the page.
use super::{Rect, Size};
use anyhow::{Context, Result};
use objc2::{define_class, msg_send, rc::Retained, MainThreadMarker, MainThreadOnly};
use objc2_app_kit::{NSView, NSWindowOrderingMode};
use objc2_foundation::{NSPoint, NSRect, NSSize};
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
    size: Size,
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
        Ok(Self { page, metal, layer, gl, size: Size::default() })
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
            *self.size.lock().unwrap() = [(r.width * scale).round() as u32, (r.height * scale).round() as u32];
        } else {
            *self.size.lock().unwrap() = [0; 2];
        }
        self.metal.setHidden(place.is_none() || milk);
        self.gl.setHidden(place.is_none() || !milk);
        CATransaction::commit();
    }
}
