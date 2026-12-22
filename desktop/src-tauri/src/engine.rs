//! The render thread: takes sound, draws with the engine whose view is showing.
use crate::{milkdrop::{Canvas, Milkdrop}, stage::Size, themes::Themes};
use anyhow::Result;
use belviz::{sound::Sound, Track};
use std::{
    path::PathBuf,
    sync::{atomic::{AtomicBool, Ordering}, mpsc::{Receiver, TryRecvError}, Arc},
    time::{Duration, Instant},
};

pub enum Message {
    Sound { rate: u32, pcm: Vec<f32> },
    Song(Box<Track>),
    /// The picture of the song told last.
    Cover(Vec<u8>),
    Position(u64),
    /// At most 30 pictures a second.
    Limit(bool),
    /// A theme's file name, or a MilkDrop preset's file.
    Theme(String),
    Milk(PathBuf),
}
pub struct Start {
    pub instance: wgpu::Instance,
    pub surface: wgpu::Surface<'static>,
    pub canvas: Canvas,
    pub size: Size,
    pub milk: Arc<AtomicBool>,
    pub theme: PathBuf,
    pub cache: PathBuf,
    /// Told the frame rate twice a second while something is drawn.
    pub report: Box<dyn Fn(String) + Send>,
}

pub fn run(start: Start, inbox: Receiver<Message>) -> Result<()> {
    let mut themes = Themes::new(&start.instance, start.surface, &start.theme, &start.cache)?;
    println!("belviz: {}", themes.title());
    let mut milk = Milkdrop::new(start.canvas)?;
    let mut sound = Sound::new(48000);
    let clock = Instant::now();
    let (mut frames, mut since, mut messages, mut samples, mut peak, mut work) = (0u32, Instant::now(), 0u32, 0usize, 0f32, 0f32);
    let (mut song, mut limit, mut next) = (Track::default(), false, Instant::now());
    let (mut counted, mut worked, mut told) = (0u32, 0f32, Instant::now());
    loop {
        loop {
            match inbox.try_recv() {
                Ok(Message::Sound { rate, pcm }) => {
                    messages += 1;
                    samples += pcm.len() / 2;
                    peak = pcm.iter().fold(peak, |p, s| p.max(s.abs()));
                    if start.milk.load(Ordering::Relaxed) { milk.push(&pcm) }
                    sound.set_rate(rate);
                    sound.push(&pcm, 2);
                }
                Ok(Message::Song(track)) => {
                    song = *track;
                    themes.set_track(song.clone());
                }
                Ok(Message::Cover(bytes)) => match image::load_from_memory(&bytes) {
                    Ok(cover) => {
                        song.cover = Some(Arc::new(cover.to_rgba8()));
                        themes.set_track(song.clone());
                    }
                    Err(e) => eprintln!("cover: {e}"),
                },
                Ok(Message::Position(seconds)) => themes.set_position(seconds),
                Ok(Message::Limit(on)) => limit = on,
                Ok(Message::Theme(file)) => themes.show(&file, clock.elapsed().as_secs_f32()),
                Ok(Message::Milk(file)) => match std::fs::read(&file).map_err(Into::into).and_then(|b| milk.load(&String::from_utf8_lossy(&b))) {
                    Ok(()) => println!("milkdrop: {}", file.display()),
                    Err(e) => eprintln!("milkdrop: {}: {e:#}", file.display()),
                },
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => return Ok(()),
            }
        }
        let size = *start.size.lock().unwrap();
        if size[0] == 0 {
            std::thread::sleep(Duration::from_millis(50));
        } else {
            if limit {
                std::thread::sleep(next.saturating_duration_since(Instant::now()));
                next = next.max(Instant::now() - Duration::from_millis(33)) + Duration::from_nanos(33_333_333);
            }
            let began = Instant::now();
            let time = clock.elapsed().as_secs_f32();
            if start.milk.load(Ordering::Relaxed) {
                milk.draw(size)?;
            } else if !themes.draw(size, time, sound.frame(time))? {
                std::thread::sleep(Duration::from_millis(10));
            }
            frames += 1;
            counted += 1;
            let took = began.elapsed().as_secs_f32() * 1000.;
            work = work.max(took);
            worked += took;
            let past = told.elapsed().as_secs_f32();
            if past > 0.5 {
                // Drawing waits for the screen, so its time says little unless it is too long.
                (start.report)(format!("{:.0} fps · {:.1} ms", counted as f32 / past, worked / counted as f32));
                (counted, worked, told) = (0, 0., Instant::now());
            }
        }
        let past = since.elapsed().as_secs_f32();
        if past >= 5. {
            println!("engine: {:.1} fps, longest {work:.0} ms, {}x{}, {}; sound: {:.0} messages/s, {:.0} samples/s, peak {peak:.2}",
                frames as f32 / past, size[0], size[1], if start.milk.load(Ordering::Relaxed) { "projectM" } else { "BelViz" },
                messages as f32 / past, samples as f32 / past);
            (frames, messages, samples, peak, work, since) = (0, 0, 0, 0., 0., Instant::now());
        }
    }
}
