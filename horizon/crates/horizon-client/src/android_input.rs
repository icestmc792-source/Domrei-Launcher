//! The launcher's touch HUD input ring (see `HorizonInputRing.kt`).
#![cfg(target_os = "android")]

use std::os::unix::fs::FileExt;
use std::sync::Mutex;
use std::sync::OnceLock;
use std::time::Duration;

#[derive(Clone, Debug)]
pub enum Event {
    Look { dx: f32, dy: f32 },
    Mouse { button: u8, pressed: bool },
    Key { glfw: u16, pressed: bool },
    Pointer { x: f32, y: f32, down: bool },
    Scroll { dx: f32, dy: f32 },
    Text(String),
}

static EVENTS: Mutex<Vec<Event>> = Mutex::new(Vec::new());
static WAKER: OnceLock<winit::event_loop::EventLoopProxy<()>> = OnceLock::new();

const WRITE_INDEX: u64 = 0;
const READ_INDEX: u64 = 4;
const IME_INDEX: u64 = 8;
/// 0 before the client has said anything, 1 while a screen is open, 2 during gameplay. The HUD
/// shows its drawn pointer only unless this is 2.
const GUI_INDEX: u64 = 12;
const SLOTS: u64 = 64;
const STRIDE: u64 = 24;
const CAPACITY: u32 = 32;
const TYPE_LOOK: i32 = 1;
const TYPE_MOUSE: i32 = 2;
const TYPE_KEY: i32 = 3;
const TYPE_POINTER: i32 = 4;
const TYPE_TEXT: i32 = 5;
const TYPE_SCROLL: i32 = 6;

pub fn set_waker(proxy: winit::event_loop::EventLoopProxy<()>) {
    let _ = WAKER.set(proxy);
}

fn wake() {
    if let Some(proxy) = WAKER.get() {
        let _ = proxy.send_event(());
    }
}

/// Tell the HUD whether a screen is open, so its drawn pointer appears in menus only.
pub fn set_gui_wanted(gui: bool) {
    use std::sync::atomic::{AtomicU8, Ordering};
    static LAST: AtomicU8 = AtomicU8::new(0);
    let wanted = if gui { 1_u8 } else { 2_u8 };
    if LAST.load(Ordering::Relaxed) == wanted {
        return;
    }
    let Some(path) = std::env::var_os("HORIZON_INPUT_FILE").filter(|value| !value.is_empty())
    else {
        return;
    };
    let Ok(file) = std::fs::OpenOptions::new().write(true).open(path) else {
        return;
    };
    if file
        .write_all_at(&u32::from(wanted).to_le_bytes(), GUI_INDEX)
        .is_ok()
    {
        LAST.store(wanted, Ordering::Relaxed);
    }
}

pub fn set_ime_wanted(want: bool) {
    let Some(path) = std::env::var_os("HORIZON_INPUT_FILE").filter(|value| !value.is_empty())
    else {
        return;
    };
    let Ok(file) = std::fs::OpenOptions::new().write(true).open(path) else {
        return;
    };
    let _ = file.write_all_at(&(if want { 1_u32 } else { 0_u32 }).to_le_bytes(), IME_INDEX);
}

pub fn install() {
    use std::sync::Once;
    static INSTALL: Once = Once::new();
    INSTALL.call_once(|| {
        let Some(path) = std::env::var_os("HORIZON_INPUT_FILE").filter(|value| !value.is_empty())
        else {
            println!("horizon: no HORIZON_INPUT_FILE; touch input disabled");
            return;
        };
        let path = std::path::PathBuf::from(path);
        println!("horizon: input ring at {path:?}");
        let _ = std::thread::Builder::new()
            .name("horizon-touch".to_owned())
            .spawn(move || read_ring(&path));
    });
}

pub fn take() -> Vec<Event> {
    std::mem::take(&mut *EVENTS.lock().unwrap_or_else(|poison| poison.into_inner()))
}

fn read_ring(path: &std::path::Path) {
    let mut opened = false;
    loop {
        // Read-write: the read index is the acknowledgement the HUD's writer waits for.
        if let Ok(file) = std::fs::OpenOptions::new().read(true).write(true).open(path) {
            if !opened {
                opened = true;
                println!("horizon: input ring opened");
            }
            read_once(&file);
        }
        std::thread::sleep(Duration::from_millis(4));
    }
}

fn read_once(file: &std::fs::File) {
    let mut header = [0_u8; 8];
    if file.read_exact_at(&mut header, WRITE_INDEX).is_err() {
        return;
    }
    let write = u32::from_le_bytes([header[0], header[1], header[2], header[3]]);
    let read = u32::from_le_bytes([header[4], header[5], header[6], header[7]]);
    if write == read {
        return;
    }
    let oldest = write.saturating_sub(CAPACITY);
    let start = read.max(oldest);
    if start >= write {
        return;
    }
    let mut events = Vec::with_capacity((write - start) as usize);
    let mut slot = [0_u8; STRIDE as usize];
    for index in start..write {
        let offset = SLOTS + (u64::from(index) % u64::from(CAPACITY)) * STRIDE;
        if file.read_exact_at(&mut slot, offset).is_err() {
            break;
        }
        let kind = i32::from_le_bytes([slot[0], slot[1], slot[2], slot[3]]);
        let p1 = i32::from_le_bytes([slot[4], slot[5], slot[6], slot[7]]);
        let p2 = i32::from_le_bytes([slot[8], slot[9], slot[10], slot[11]]);
        let p3 = i32::from_le_bytes([slot[12], slot[13], slot[14], slot[15]]);
        let f1 = f32::from_le_bytes([slot[16], slot[17], slot[18], slot[19]]);
        let f2 = f32::from_le_bytes([slot[20], slot[21], slot[22], slot[23]]);
        let event = match kind {
            TYPE_LOOK => Event::Look { dx: f1, dy: f2 },
            TYPE_MOUSE => Event::Mouse {
                button: u8::try_from(p1).unwrap_or(0),
                pressed: p2 != 0,
            },
            TYPE_KEY => Event::Key {
                glfw: u16::try_from(p1).unwrap_or(0),
                pressed: p3 != 0,
            },
            TYPE_POINTER => Event::Pointer {
                x: f1,
                y: f2,
                down: p1 != 0,
            },
            TYPE_SCROLL => Event::Scroll { dx: f1, dy: f2 },
            TYPE_TEXT => {
                let bytes = &slot[4..];
                let length = bytes.iter().position(|b| *b == 0).unwrap_or(bytes.len());
                Event::Text(String::from_utf8_lossy(&bytes[..length]).into_owned())
            }
            _ => continue,
        };
        events.push(event);
    }
    let _ = file.write_at(&write.to_le_bytes(), READ_INDEX);
    {
        use std::sync::atomic::{AtomicUsize, Ordering};
        static READ: AtomicUsize = AtomicUsize::new(0);
        let n = READ.fetch_add(1, Ordering::Relaxed);
        if n < 30 {
            println!("horizon: input read {} event(s) (write={write} read={read})", events.len());
        }
    }
    let mut queue = EVENTS.lock().unwrap_or_else(|poison| poison.into_inner());
    queue.extend(events);
    drop(queue);
    wake();
}
