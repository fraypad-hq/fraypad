use std::io::{ErrorKind, IsTerminal, Read};
use std::num::NonZeroU32;
use std::os::unix::net::UnixStream;
use std::os::unix::process::CommandExt;
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::rc::Rc;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use font8x8::UnicodeFonts;
use ksni::menu::{CheckmarkItem, StandardItem};
use qrcode::{Color, QrCode};
use softbuffer::{Context, Surface};
use winit::application::ApplicationHandler;
use winit::dpi::LogicalSize;
use winit::event::{ElementState, KeyEvent, MouseButton, WindowEvent};
use winit::event_loop::{ActiveEventLoop, EventLoop, EventLoopProxy};
use winit::keyboard::{Key, NamedKey};
use winit::window::{Window, WindowAttributes, WindowId};

const ICON_ARGB: &[u8] = include_bytes!("icon_32.argb");
const ICON_SVG: &[u8] = include_bytes!("logo.svg");
const POPUP_SIZE: u32 = 320;

#[derive(Clone, PartialEq, Eq)]
struct PairInfo {
    host: String,
    port: u16,
    key_b64: String,
    pin: String,
}

impl PairInfo {
    fn uri(&self) -> String {
        format!("fraypad://{}:{}/{}", self.host, self.port, self.key_b64)
    }
}

#[derive(Debug, Clone, Copy)]
enum AppEvent {
    TogglePopup,
    ShowPopup,
    RefreshPopup,
    Quit,
}

struct FraypadTray {
    info: Arc<Mutex<Option<PairInfo>>>,
    proxy: EventLoopProxy<AppEvent>,
}

impl ksni::Tray for FraypadTray {
    fn id(&self) -> String {
        "fraypad-tray".to_string()
    }

    fn title(&self) -> String {
        "Fraypad".to_string()
    }

    fn icon_pixmap(&self) -> Vec<ksni::Icon> {
        vec![ksni::Icon {
            width: 32,
            height: 32,
            data: ICON_ARGB.to_vec(),
        }]
    }

    fn tool_tip(&self) -> ksni::ToolTip {
        let desc = self.info.lock().ok().and_then(|g| g.clone()).map_or_else(
            || "Server not running".to_string(),
            |i| format!("{}:{}  |  PIN: {}", i.host, i.port, i.pin),
        );
        ksni::ToolTip {
            title: "Fraypad".to_string(),
            description: desc,
            ..Default::default()
        }
    }

    fn activate(&mut self, _x: i32, _y: i32) {
        let _ = self.proxy.send_event(AppEvent::TogglePopup);
    }

    fn menu(&self) -> Vec<ksni::MenuItem<Self>> {
        vec![
            StandardItem {
                label: "Show QR & PIN".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.proxy.send_event(AppEvent::ShowPopup);
                }),
                ..Default::default()
            }
            .into(),
            CheckmarkItem {
                label: "Start on login".to_string(),
                checked: is_autostart_enabled(),
                activate: Box::new(|_| {
                    toggle_autostart();
                }),
                ..Default::default()
            }
            .into(),
            StandardItem {
                label: "Quit".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.proxy.send_event(AppEvent::Quit);
                }),
                ..Default::default()
            }
            .into(),
        ]
    }
}

struct PopupApp {
    info: Arc<Mutex<Option<PairInfo>>>,
    owned_server: Option<Child>,
    window: Option<Rc<Window>>,
    surface: Option<Surface<Rc<Window>, Rc<Window>>>,
}

impl PopupApp {
    fn open_or_focus(&mut self, event_loop: &ActiveEventLoop) {
        if let Some(win) = &self.window {
            win.focus_window();
            win.request_redraw();
            return;
        }
        let attrs = WindowAttributes::default()
            .with_title("Fraypad Pairing")
            .with_inner_size(LogicalSize::new(POPUP_SIZE, POPUP_SIZE))
            .with_decorations(false)
            .with_resizable(false);
        let Ok(win) = event_loop.create_window(attrs) else {
            return;
        };
        let win = Rc::new(win);
        let Ok(ctx) = Context::new(win.clone()) else {
            return;
        };
        let Ok(surface) = Surface::new(&ctx, win.clone()) else {
            return;
        };
        win.request_redraw();
        self.window = Some(win);
        self.surface = Some(surface);
    }

    fn close_popup(&mut self) {
        self.surface = None;
        self.window = None;
    }

    fn redraw(&mut self) {
        let (Some(win), Some(surface)) = (&self.window, &mut self.surface) else {
            return;
        };
        let size = win.inner_size();
        let (Some(w), Some(h)) = (NonZeroU32::new(size.width), NonZeroU32::new(size.height)) else {
            return;
        };
        if surface.resize(w, h).is_err() {
            return;
        }
        let Ok(mut buf) = surface.buffer_mut() else {
            return;
        };
        let info = self.info.lock().ok().and_then(|g| g.clone());
        draw_popup(&mut buf, w.get() as usize, h.get() as usize, info.as_ref());
        let _ = buf.present();
    }
}

impl ApplicationHandler<AppEvent> for PopupApp {
    fn resumed(&mut self, _event_loop: &ActiveEventLoop) {}

    fn user_event(&mut self, event_loop: &ActiveEventLoop, event: AppEvent) {
        match event {
            AppEvent::TogglePopup => {
                if self.window.is_some() {
                    self.close_popup();
                } else {
                    self.open_or_focus(event_loop);
                }
            }
            AppEvent::ShowPopup => self.open_or_focus(event_loop),
            AppEvent::RefreshPopup => {
                if let Some(win) = &self.window {
                    win.request_redraw();
                }
            }
            AppEvent::Quit => {
                if let Some(mut child) = self.owned_server.take()
                    && matches!(child.try_wait(), Ok(None))
                {
                    let _ = child.kill();
                    let _ = child.wait();
                }
                event_loop.exit();
            }
        }
    }

    fn window_event(&mut self, _el: &ActiveEventLoop, id: WindowId, event: WindowEvent) {
        if self.window.as_ref().is_none_or(|w| w.id() != id) {
            return;
        }
        match event {
            WindowEvent::CloseRequested
            | WindowEvent::MouseInput {
                button: MouseButton::Left,
                state: ElementState::Pressed,
                ..
            } => self.close_popup(),
            WindowEvent::KeyboardInput {
                event:
                    KeyEvent {
                        logical_key: Key::Named(NamedKey::Escape),
                        state: ElementState::Pressed,
                        ..
                    },
                ..
            } => self.close_popup(),
            WindowEvent::RedrawRequested => self.redraw(),
            _ => {}
        }
    }
}

struct Canvas<'a> {
    buf: &'a mut [u32],
    w: usize,
    h: usize,
}

impl Canvas<'_> {
    fn fill_rect(&mut self, x: usize, y: usize, rw: usize, rh: usize, col: u32) {
        let x_end = (x + rw).min(self.w);
        let y_end = (y + rh).min(self.h);
        for py in y..y_end {
            self.buf[py * self.w + x..py * self.w + x_end].fill(col);
        }
    }

    fn draw_text_centered(&mut self, y: usize, text: &str, scale: usize, col: u32) {
        let text_w = text.chars().count() * 8 * scale;
        let mut cx = self.w.saturating_sub(text_w) / 2;
        for ch in text.chars() {
            if let Some(glyph) = font8x8::BASIC_FONTS.get(ch) {
                for (gy, row) in glyph.iter().enumerate() {
                    for gx in 0..8 {
                        if (row >> gx) & 1 != 0 {
                            self.fill_rect(cx + gx * scale, y + gy * scale, scale, scale, col);
                        }
                    }
                }
            }
            cx += 8 * scale;
        }
    }
}

fn draw_popup(buf: &mut [u32], w: usize, h: usize, info: Option<&PairInfo>) {
    buf.fill(0x0014_1821);
    let mut canvas = Canvas { buf, w, h };

    let Some(info) = info else {
        canvas.draw_text_centered(h / 2 - 8, "Server not running", 2, 0x00E6_EDF3);
        return;
    };

    if let Ok(code) = QrCode::new(info.uri().as_bytes()) {
        let mods = code.width();
        let box_size = (w.min(h).saturating_sub(104)).min(216);
        let quiet = 2usize;
        let total = mods + quiet * 2;
        let scale = (box_size / total).max(1);
        let qr_px = total * scale;
        let gap1 = 14usize;
        let addr_h = 16usize;
        let gap2 = 12usize;
        let pin_h = 24usize;
        let total_h = qr_px + gap1 + addr_h + gap2 + pin_h;

        let ox = (w.saturating_sub(qr_px)) / 2;
        let oy = (h.saturating_sub(total_h)) / 2;

        canvas.fill_rect(ox, oy, qr_px, qr_px, 0x00FF_FFFF);
        for y in 0..mods {
            for x in 0..mods {
                if code[(x, y)] == Color::Dark {
                    canvas.fill_rect(
                        ox + (x + quiet) * scale,
                        oy + (y + quiet) * scale,
                        scale,
                        scale,
                        0x0011_141C,
                    );
                }
            }
        }

        let addr_y = oy + qr_px + gap1;
        let addr = format!("{}:{}", info.host, info.port);
        canvas.draw_text_centered(addr_y, &addr, 2, 0x009E_B4D8);

        let pin_y = addr_y + addr_h + gap2;
        let pin = format!("PIN: {}", info.pin);
        canvas.draw_text_centered(pin_y, &pin, 3, 0x00FF_FFFF);
    }
}

fn autostart_path() -> Option<PathBuf> {
    let config = std::env::var_os("XDG_CONFIG_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join(".config"))
        })?;
    Some(config.join("autostart").join("fraypad-tray.desktop"))
}

fn is_autostart_enabled() -> bool {
    autostart_path().is_some_and(|p| p.is_file())
}

fn ensure_local_icon() -> Option<String> {
    let sys_icon = PathBuf::from("/usr/share/icons/hicolor/scalable/apps/fraypad.svg");
    if sys_icon.is_file() {
        return Some("fraypad".to_string());
    }
    let data_home = std::env::var_os("XDG_DATA_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join(".local/share"))
        })?;
    let icon_path = data_home.join("icons/fraypad.svg");
    if let Some(parent) = icon_path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(&icon_path, ICON_SVG);
    Some(icon_path.display().to_string())
}

fn toggle_autostart() {
    let Some(path) = autostart_path() else {
        return;
    };
    if path.is_file() {
        let _ = std::fs::remove_file(path);
        return;
    }
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let icon = ensure_local_icon().unwrap_or_else(|| "fraypad".to_string());
    let entry = format!(
        "[Desktop Entry]\n\
         Type=Application\n\
         Name=Fraypad\n\
         Comment=Wireless Xbox 360 controller, trackpad, and keyboard server\n\
         Exec=\"{}\"\n\
         Icon={icon}\n\
         Terminal=false\n\
         Categories=Utility;Game;\n\
         StartupNotify=false\n",
        exe.display()
    );
    let _ = std::fs::write(path, entry);
}

fn pair_socket_path() -> PathBuf {
    std::env::var_os("XDG_RUNTIME_DIR")
        .filter(|s| !s.is_empty())
        .map_or_else(std::env::temp_dir, PathBuf::from)
        .join("fraypad.sock")
}

fn read_pair_info() -> Option<PairInfo> {
    let mut stream = UnixStream::connect(pair_socket_path()).ok()?;
    let mut raw = String::new();
    stream.read_to_string(&mut raw).ok()?;
    let parts: Vec<&str> = raw.trim_end_matches(['\r', '\n']).split('\t').collect();
    if parts.len() < 4 {
        return None;
    }
    let port = parts[1].parse::<u16>().ok()?;
    Some(PairInfo {
        host: parts[0].to_string(),
        port,
        key_b64: parts[2].to_string(),
        pin: parts[3].to_string(),
    })
}

fn maybe_spawn_server() -> Option<Child> {
    match UnixStream::connect(pair_socket_path()) {
        Ok(_) => return None,
        Err(e) if matches!(e.kind(), ErrorKind::NotFound | ErrorKind::ConnectionRefused) => {}
        Err(_) => return None,
    }

    let sibling = std::env::current_exe()
        .ok()
        .map(|p| p.with_file_name("fraypad"))
        .filter(|p| p.is_file());
    let bin = sibling
        .as_deref()
        .unwrap_or_else(|| std::path::Path::new("fraypad"));

    Command::new(bin)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .ok()
}

fn maybe_detach() -> bool {
    let mut foreground = false;
    for arg in std::env::args().skip(1) {
        match arg.as_str() {
            "-f" | "--foreground" => foreground = true,
            "-h" | "--help" => {
                println!(
                    "fraypad-tray {}\n\nUsage: fraypad-tray [OPTIONS]\n\nOptions:\n  -f, --foreground  Stay attached to the terminal\n  -h, --help        Print help\n  -V, --version     Print version",
                    env!("CARGO_PKG_VERSION")
                );
                return false;
            }
            "-V" | "--version" => {
                println!("fraypad-tray {}", env!("CARGO_PKG_VERSION"));
                return false;
            }
            other => {
                eprintln!("Unknown argument '{other}'. Pass --help for usage.");
                std::process::exit(2);
            }
        }
    }

    if !foreground && std::io::stdout().is_terminal() {
        let Ok(exe) = std::env::current_exe() else {
            return true;
        };
        if Command::new(exe)
            .arg("--foreground")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .process_group(0)
            .spawn()
            .is_ok()
        {
            return false;
        }
    }
    true
}

fn main() {
    if !maybe_detach() {
        return;
    }

    let owned_server = maybe_spawn_server();
    let initial = read_pair_info();
    let info = Arc::new(Mutex::new(initial));

    let event_loop = EventLoop::<AppEvent>::with_user_event()
        .build()
        .expect("Failed to create event loop");
    let proxy = event_loop.create_proxy();

    let tray = FraypadTray {
        info: info.clone(),
        proxy: proxy.clone(),
    };
    let service = ksni::TrayService::new(tray);
    let handle = service.handle();
    service.spawn();

    let info_poll = info.clone();
    std::thread::spawn(move || {
        loop {
            std::thread::sleep(Duration::from_secs(2));
            let next = read_pair_info();
            let changed = {
                let mut guard = info_poll.lock().unwrap();
                if *guard != next {
                    *guard = next;
                    true
                } else {
                    false
                }
            };
            if changed {
                handle.update(|_| {});
                let _ = proxy.send_event(AppEvent::RefreshPopup);
            }
        }
    });

    let mut app = PopupApp {
        info,
        owned_server,
        window: None,
        surface: None,
    };
    let _ = event_loop.run_app(&mut app);
}
