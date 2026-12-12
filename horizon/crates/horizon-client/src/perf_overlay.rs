//! The performance overlay (Horizon's Overlay setting): frames per second, and on
//! the graph mode a graph of recent frame times.
use crate::{
    graphics::Overlay,
    hud::{HudAtlas, HudBatch, HudGlyphScratch, rgba},
};
use std::cell::RefCell;
use std::collections::VecDeque;
use std::fmt::Write as _;

const HISTORY: usize = 160;

thread_local! {
    static OVERLAY_GLYPH_SCRATCH: RefCell<Option<HudGlyphScratch>> =
        const { RefCell::new(None) };
}

struct StackStr<const N: usize> {
    buf: [u8; N],
    len: usize,
}
impl<const N: usize> StackStr<N> {
    #[inline]
    fn new() -> Self {
        Self {
            buf: [0; N],
            len: 0,
        }
    }
    #[inline]
    fn as_str(&self) -> &str {
        std::str::from_utf8(&self.buf[..self.len]).unwrap_or("")
    }
}
impl<const N: usize> std::fmt::Write for StackStr<N> {
    #[inline]
    fn write_str(&mut self, s: &str) -> std::fmt::Result {
        let bytes = s.as_bytes();
        let rem = N.saturating_sub(self.len);
        let take = bytes.len().min(rem);
        self.buf[self.len..self.len + take].copy_from_slice(&bytes[..take]);
        self.len += take;
        Ok(())
    }
}

#[derive(Default)]
pub struct FrameGraph {
    /// Frame, CPU, GPU and wait milliseconds of recent frames, oldest first.
    frames: VecDeque<(f32, f32, f32, f32)>,
    /// The resolution scale Dynamic Resolution has the world at, in percent, while it is on.
    pub dynamic_scale: Option<u32>,
}
impl FrameGraph {
    /// One frame's times. `wait_ms`: the render thread blocked on the GPU or the display
    /// (acquiring, presenting, the submit thread), in the frame but in neither the CPU's time
    /// nor the GPU's.
    pub fn record(&mut self, frame_ms: f32, cpu_ms: f32, gpu_ms: Option<f32>, wait_ms: f32) {
        let gpu = gpu_ms.unwrap_or_else(|| self.frames.back().map_or(0.0, |f| f.2));
        if self.frames.len() == HISTORY {
            self.frames.pop_front();
        }
        self.frames.push_back((frame_ms, cpu_ms, gpu, wait_ms));
    }
    pub fn draw(&self, mode: Overlay, batch: &mut HudBatch, atlas: &HudAtlas) {
        if mode == Overlay::Off || self.frames.is_empty() {
            return;
        }
        let sum_frame: f32 = self.frames.iter().map(|frame| frame.0).sum();
        let frame = sum_frame / self.frames.len() as f32;
        let mut line = StackStr::<32>::new();
        let _ = write!(line, "{:.0} fps", 1000.0 / frame.max(0.001));
        let graph = mode == Overlay::Graph;
        let text_width = atlas.font.width(line.as_str()) + 6.0;
        let width = if graph {
            120.0f32.max(text_width)
        } else {
            text_width.max(60.0)
        };
        let height = 14.0 + if graph { 38.0 } else { 0.0 };
        let x = batch.width - width - 2.0;
        batch.fill(
            atlas,
            x,
            2.0,
            width,
            height,
            rgba(0, 0, 0, 144),
        );
        OVERLAY_GLYPH_SCRATCH.with(|cell| {
            let mut scratch = cell.borrow_mut();
            let scratch = scratch.get_or_insert_with(HudGlyphScratch::new);
            batch.text_with_scratch(
                atlas,
                line.as_str(),
                x + 3.0,
                4.0,
                rgba(255, 255, 255, 255),
                true,
                scratch,
            );
        });
        if !graph {
            return;
        }
        // Bars of frame time on a 0..33 ms scale; lines at 60 and 30 fps.
        let (gy, gh) = (16.0, 36.0);
        let scale = gh / 33.3;
        let bar = (width - 6.0) / HISTORY as f32;
        for (i, &(ms, _, _, _)) in self.frames.iter().enumerate() {
            let height = (ms * scale).min(gh);
            let bx = x + 3.0 + i as f32 * bar;
            let color = if ms > 33.3 {
                rgba(240, 90, 80, 255)
            } else if ms > 16.7 {
                rgba(240, 200, 90, 255)
            } else {
                rgba(110, 210, 120, 255)
            };
            batch.fill(atlas, bx, gy + gh - height, bar.max(1.0), height, color);
        }
        for target in [16.7, 33.3] {
            let ly = gy + gh - target * scale;
            batch.fill(
                atlas,
                x + 3.0,
                ly,
                width - 6.0,
                1.0,
                rgba(255, 255, 255, 90),
            );
        }
    }
}
