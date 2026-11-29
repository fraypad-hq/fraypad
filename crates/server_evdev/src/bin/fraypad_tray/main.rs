//! Minimal system tray companion for Fraypad.

use std::fs::{File, OpenOptions, TryLockError};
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

#[derive(Clone, Copy, PartialEq, Eq)]
enum ServerMode {
    External,
    Owned,
    Systemd,
    MissingBinary,
    UinputPermissionDenied,
}

#[derive(Clone, PartialEq, Eq)]
struct TrayState {
    info: Option<PairInfo>,
    mode: ServerMode,
    no_kbm: bool,
}

#[derive(Debug, Clone, Copy)]
enum AppEvent {
    TogglePopup,
    ShowPopup,
    ToggleNoKbm,
    GrantUinputAccess,
    RefreshPopup,
    Quit,
}

struct FraypadTray {
    state: Arc<Mutex<TrayState>>,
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
        let desc = self.state.lock().ok().map_or_else(
            || "Server not running".to_string(),
            |s| match &s.info {
                Some(i) => format!("{}:{}  |  PIN: {}", i.host, i.port, i.pin),
                None if s.mode == ServerMode::MissingBinary => {
                    "fraypad not found in PATH".to_string()
                }
                None if s.mode == ServerMode::UinputPermissionDenied => {
                    "Missing /dev/uinput access".to_string()
                }
                None => "Server not running".to_string(),
            },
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
        let (no_kbm, can_toggle_kbm, needs_uinput) =
            self.state.lock().ok().map_or((false, false, false), |s| {
                (
                    s.no_kbm,
                    matches!(s.mode, ServerMode::Owned | ServerMode::Systemd) || s.info.is_none(),
                    s.mode == ServerMode::UinputPermissionDenied,
                )
            });
        let mut items: Vec<ksni::MenuItem<Self>> = vec![
            StandardItem {
                label: "Show QR & PIN".to_string(),
                activate: Box::new(|this: &mut Self| {
                    let _ = this.proxy.send_event(AppEvent::ShowPopup);
                }),
                ..Default::default()
            }
            .into(),
        ];
        if needs_uinput {
            items.push(
                StandardItem {
                    label: "Grant /dev/uinput access".to_string(),
                    activate: Box::new(|this: &mut Self| {
                        let _ = this.proxy.send_event(AppEvent::GrantUinputAccess);
                    }),
                    ..Default::default()
                }
                .into(),
            );
        }
        items.extend([
            CheckmarkItem {
                label: "Gamepad-only (No KBM)".to_string(),
                checked: no_kbm,
                enabled: can_toggle_kbm,
                activate: Box::new(|this: &mut Self| {
                    let _ = this.proxy.send_event(AppEvent::ToggleNoKbm);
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
        ]);
        items
    }
}

struct PopupApp {
    state: Arc<Mutex<TrayState>>,
    handle: ksni::Handle<FraypadTray>,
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
        let state = self.state.lock().ok().map(|g| g.clone());
        draw_popup(&mut buf, w.get() as usize, h.get() as usize, state.as_ref());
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
            AppEvent::ToggleNoKbm => {
                let next_no_kbm = {
                    let mut guard = self.state.lock().unwrap();
                    guard.no_kbm = !guard.no_kbm;
                    guard.no_kbm
                };
                save_no_kbm(next_no_kbm);
                if self.owned_server.is_none() && is_systemd_service_active() {
                    apply_systemd_no_kbm(next_no_kbm);
                    let mut guard = self.state.lock().unwrap();
                    guard.mode = ServerMode::Systemd;
                    guard.info = read_pair_info();
                } else {
                    if let Some(mut child) = self.owned_server.take()
                        && matches!(child.try_wait(), Ok(None))
                    {
                        let _ = child.kill();
                        let _ = child.wait();
                    }
                    let (child, mode) = maybe_spawn_server(next_no_kbm);
                    self.owned_server = child;
                    let mut guard = self.state.lock().unwrap();
                    guard.mode = mode;
                    guard.info = read_pair_info();
                    drop(guard);
                }
                self.handle.update(|_| {});
                if let Some(win) = &self.window {
                    win.request_redraw();
                }
            }
            AppEvent::GrantUinputAccess => {
                let status = Command::new(resolve_fraypad_bin())
                    .arg("install-rule")
                    .stdin(Stdio::null())
                    .status();
                if status.is_ok_and(|s| s.success()) {
                    let no_kbm = self.state.lock().unwrap().no_kbm;
                    let (child, mode) = maybe_spawn_server(no_kbm);
                    self.owned_server = child;
                    let mut guard = self.state.lock().unwrap();
                    guard.mode = mode;
                    guard.info = read_pair_info();
                    drop(guard);
                    self.handle.update(|_| {});
                    if let Some(win) = &self.window {
                        win.request_redraw();
                    }
                }
            }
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
            }
            | WindowEvent::KeyboardInput {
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

fn draw_popup(buf: &mut [u32], w: usize, h: usize, state: Option<&TrayState>) {
    buf.fill(0x0014_1821);
    let mut canvas = Canvas { buf, w, h };

    let Some(info) = state.and_then(|s| s.info.as_ref()) else {
        let msg = match state.map(|s| s.mode) {
            Some(ServerMode::MissingBinary) => "fraypad not found",
            Some(ServerMode::UinputPermissionDenied) => "No /dev/uinput access",
            _ => "Server not running",
        };
        canvas.draw_text_centered(h / 2 - 8, msg, 2, 0x00E6_EDF3);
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

fn config_dir() -> Option<PathBuf> {
    std::env::var_os("XDG_CONFIG_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join(".config"))
        })
}

fn tray_conf_path() -> Option<PathBuf> {
    Some(config_dir()?.join("fraypad").join("tray.conf"))
}

fn load_no_kbm() -> bool {
    tray_conf_path()
        .and_then(|p| std::fs::read_to_string(p).ok())
        .is_some_and(|s| s.lines().any(|l| l.trim() == "no_kbm=true"))
}

fn save_no_kbm(no_kbm: bool) {
    let Some(path) = tray_conf_path() else {
        return;
    };
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(path, format!("no_kbm={no_kbm}\n"));
}

fn autostart_path() -> Option<PathBuf> {
    Some(config_dir()?.join("autostart").join("fraypad-tray.desktop"))
}

fn is_autostart_enabled() -> bool {
    autostart_path().is_some_and(|p| p.is_file())
}

fn data_home() -> Option<PathBuf> {
    std::env::var_os("XDG_DATA_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join(".local/share"))
        })
}

fn ensure_local_icon() -> Option<String> {
    let sys_icon = PathBuf::from("/usr/share/icons/hicolor/scalable/apps/fraypad.svg");
    if sys_icon.is_file() {
        return Some("fraypad".to_string());
    }
    let icon_path = data_home()?.join("icons/fraypad.svg");
    if let Some(parent) = icon_path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(&icon_path, ICON_SVG);
    Some(icon_path.display().to_string())
}

fn format_exec_target(exe: &std::path::Path) -> String {
    if matches!(
        exe.parent().and_then(|p| p.to_str()),
        Some("/usr/bin" | "/usr/local/bin")
    ) && let Some(name) = exe.file_name().and_then(|n| n.to_str())
    {
        return name.to_string();
    }
    format!("\"{}\"", exe.display())
}

fn desktop_entry_content(exe: &std::path::Path) -> String {
    let icon = ensure_local_icon().unwrap_or_else(|| "fraypad".to_string());
    format!(
        "[Desktop Entry]\n\
         Type=Application\n\
         Name=Fraypad\n\
         Comment=Wireless Xbox 360 controller, trackpad, and keyboard server\n\
         Exec={}\n\
         Icon={icon}\n\
         Terminal=false\n\
         Categories=Utility;Game;\n\
         StartupNotify=false\n",
        format_exec_target(exe)
    )
}

fn heal_stale_desktop_entries() {
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    let candidates = [
        autostart_path(),
        data_home().map(|d| d.join("applications/fraypad-tray.desktop")),
    ];
    for path in candidates.into_iter().flatten() {
        let Ok(content) = std::fs::read_to_string(&path) else {
            continue;
        };
        let Some(exec_line) = content.lines().find(|l| l.starts_with("Exec=")) else {
            continue;
        };
        let target = exec_line["Exec=".len()..].trim().trim_matches('"');
        if target.contains('/') && !std::path::Path::new(target).is_file() {
            let _ = std::fs::write(&path, desktop_entry_content(&exe));
        }
    }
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
    let _ = std::fs::write(path, desktop_entry_content(&exe));
}

fn install_desktop() {
    let Some(app_dir) = data_home().map(|d| d.join("applications")) else {
        eprintln!("Could not determine XDG_DATA_HOME or HOME.");
        std::process::exit(1);
    };
    let Ok(exe) = std::env::current_exe() else {
        eprintln!("Failed to resolve current executable path.");
        std::process::exit(1);
    };
    if let Err(e) = std::fs::create_dir_all(&app_dir) {
        eprintln!("Failed to create {}: {e}", app_dir.display());
        std::process::exit(1);
    }
    let path = app_dir.join("fraypad-tray.desktop");
    if let Err(e) = std::fs::write(&path, desktop_entry_content(&exe)) {
        eprintln!("Failed to write {}: {e}", path.display());
        std::process::exit(1);
    }
    println!("Installed {}", path.display());
}

fn uninstall_desktop() {
    let Some(path) = data_home().map(|d| d.join("applications/fraypad-tray.desktop")) else {
        return;
    };
    match std::fs::remove_file(&path) {
        Ok(()) => println!("Removed {}", path.display()),
        Err(e) if e.kind() == ErrorKind::NotFound => {
            println!("Desktop entry {} is not installed.", path.display());
        }
        Err(e) => {
            eprintln!("Failed to remove {}: {e}", path.display());
            std::process::exit(1);
        }
    }
}

fn runtime_dir() -> PathBuf {
    std::env::var_os("XDG_RUNTIME_DIR")
        .filter(|s| !s.is_empty())
        .map_or_else(std::env::temp_dir, PathBuf::from)
}

fn acquire_tray_lock() -> Option<File> {
    let path = runtime_dir().join("fraypad-tray.lock");
    let Ok(file) = OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(path)
    else {
        return None;
    };
    match file.try_lock() {
        Ok(()) => Some(file),
        Err(TryLockError::WouldBlock) => std::process::exit(0),
        Err(TryLockError::Error(_)) => None,
    }
}

fn pair_socket_path() -> PathBuf {
    runtime_dir().join("fraypad.sock")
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

fn systemd_dropin_path() -> Option<PathBuf> {
    Some(
        config_dir()?
            .join("systemd/user/fraypad.service.d")
            .join("no-kbm.conf"),
    )
}

fn is_systemd_service_active() -> bool {
    Command::new("systemctl")
        .args(["--user", "is-active", "--quiet", "fraypad.service"])
        .status()
        .is_ok_and(|s| s.success())
}

fn resolve_systemd_exec_start() -> String {
    if let Some(unit_path) = config_dir().map(|d| d.join("systemd/user/fraypad.service"))
        && let Ok(content) = std::fs::read_to_string(unit_path)
        && let Some(line) = content.lines().find(|l| l.starts_with("ExecStart="))
    {
        return line["ExecStart=".len()..].trim().to_string();
    }
    let bin = resolve_fraypad_bin();
    format!("\"{}\"", bin.display())
}

fn apply_systemd_no_kbm(no_kbm: bool) {
    let Some(dropin) = systemd_dropin_path() else {
        return;
    };
    if no_kbm {
        if let Some(parent) = dropin.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let exec = resolve_systemd_exec_start();
        let content = format!("[Service]\nExecStart=\nExecStart={exec} --no-kbm\n");
        let _ = std::fs::write(&dropin, content);
    } else if dropin.is_file() {
        let _ = std::fs::remove_file(&dropin);
    }
    let _ = Command::new("systemctl")
        .args(["--user", "daemon-reload"])
        .status();
    let _ = Command::new("systemctl")
        .args(["--user", "restart", "fraypad.service"])
        .status();
}

fn resolve_fraypad_bin() -> PathBuf {
    std::env::current_exe()
        .ok()
        .map(|p| p.with_file_name("fraypad"))
        .filter(|p| p.is_file())
        .unwrap_or_else(|| PathBuf::from("fraypad"))
}

fn uinput_permission_denied() -> bool {
    matches!(
        OpenOptions::new().read(true).write(true).open("/dev/uinput"),
        Err(e) if e.kind() == ErrorKind::PermissionDenied
    )
}

fn maybe_spawn_server(no_kbm: bool) -> (Option<Child>, ServerMode) {
    match UnixStream::connect(pair_socket_path()) {
        Err(e) if matches!(e.kind(), ErrorKind::NotFound | ErrorKind::ConnectionRefused) => {}
        Ok(_) | Err(_) => {
            let mode = if is_systemd_service_active() {
                ServerMode::Systemd
            } else {
                ServerMode::External
            };
            return (None, mode);
        }
    }

    if uinput_permission_denied() {
        return (None, ServerMode::UinputPermissionDenied);
    }

    let bin = resolve_fraypad_bin();
    let mut cmd = Command::new(bin);
    if no_kbm {
        cmd.arg("--no-kbm");
    }
    match cmd
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
    {
        Ok(child) => (Some(child), ServerMode::Owned),
        Err(e) if e.kind() == ErrorKind::NotFound => (None, ServerMode::MissingBinary),
        Err(_) => (None, ServerMode::External),
    }
}

fn maybe_detach() -> bool {
    let mut foreground = false;
    for arg in std::env::args().skip(1) {
        match arg.as_str() {
            "install-desktop" => {
                install_desktop();
                return false;
            }
            "uninstall-desktop" => {
                uninstall_desktop();
                return false;
            }
            "-f" | "--foreground" => foreground = true,
            "-h" | "--help" => {
                println!(
                    "fraypad-tray {}\n\nUsage: fraypad-tray [OPTIONS]\n       fraypad-tray <COMMAND>\n\nCommands:\n  install-desktop    Install app-menu desktop entry (~/.local/share/applications)\n  uninstall-desktop  Remove app-menu desktop entry\n\nOptions:\n  -f, --foreground  Stay attached to the terminal\n  -h, --help        Print help\n  -V, --version     Print version",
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

    let _tray_lock = acquire_tray_lock();
    heal_stale_desktop_entries();

    let (owned_server, mode) = maybe_spawn_server(load_no_kbm());
    let no_kbm = if mode == ServerMode::Systemd {
        systemd_dropin_path().is_some_and(|p| p.is_file())
    } else {
        load_no_kbm()
    };
    let initial = TrayState {
        info: read_pair_info(),
        mode,
        no_kbm,
    };
    let state = Arc::new(Mutex::new(initial));

    let event_loop = EventLoop::<AppEvent>::with_user_event()
        .build()
        .expect("Failed to create event loop");
    let proxy = event_loop.create_proxy();

    let tray = FraypadTray {
        state: state.clone(),
        proxy: proxy.clone(),
    };
    let service = ksni::TrayService::new(tray);
    let handle = service.handle();
    service.spawn();

    let state_poll = state.clone();
    let handle_poll = handle.clone();
    std::thread::spawn(move || {
        loop {
            std::thread::sleep(Duration::from_secs(2));
            let next = read_pair_info();
            let changed = {
                let mut guard = state_poll.lock().unwrap();
                if guard.info == next {
                    false
                } else {
                    guard.info = next;
                    true
                }
            };
            if changed {
                handle_poll.update(|_| {});
                let _ = proxy.send_event(AppEvent::RefreshPopup);
            }
        }
    });

    let mut app = PopupApp {
        state,
        handle,
        owned_server,
        window: None,
        surface: None,
    };
    let _ = event_loop.run_app(&mut app);
}
