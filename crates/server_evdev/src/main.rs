//! Linux `uinput`/`evdev` UDP server binary for Fraypad.

mod service;
mod udev;
mod uinput;

use std::collections::{HashMap, VecDeque};
use std::fs::{File, OpenOptions, TryLockError};
use std::io::{ErrorKind, IsTerminal, Read, Seek, SeekFrom, Write};
use std::net::UdpSocket;
use std::os::fd::{AsFd, AsRawFd};
use std::os::unix::fs::PermissionsExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use chacha20poly1305::aead::{OsRng, rand_core::RngCore};
use evdev::{EventSummary, FFEffectKind, InputEvent, UInputCode, uinput::VirtualDevice};
use fraypad_protocol::codes;
use fraypad_server_core::{
    Backend, Config, InputEvent as CoreEvent, Reply, Rumble, ServerCore, Target,
};
use nix::errno::Errno;
use nix::fcntl::{F_SETFL, OFlag, fcntl};
use nix::poll::{PollFd, PollFlags, PollTimeout, poll};
use nix::sys::signal::{SigHandler, Signal, signal};
use qrcode::{QrCode, render::unicode};

const DEFAULT_BIND: &str = "0.0.0.0";
const DEFAULT_PORT: u16 = 54321;
const PORT_FALLBACK_COUNT: u16 = 5;
const PIN_ROTATE_INTERVAL: Duration = Duration::from_secs(300);

static SHUTDOWN: AtomicBool = AtomicBool::new(false);

extern "C" fn handle_shutdown(_sig: i32) {
    SHUTDOWN.store(true, Ordering::Relaxed);
}

#[derive(Clone, Copy)]
struct FfEffect {
    strong: u16,
    weak: u16,
    length_ms: u16,
}

#[derive(Default)]
struct FfTable {
    effects: HashMap<u16, FfEffect>,
    pending: VecDeque<Rumble>,
}

struct EvdevBackend {
    pads: [Option<VirtualDevice>; fraypad_server_core::MAX_PLAYERS],
    ff: [FfTable; fraypad_server_core::MAX_PLAYERS],
    mouseboard: Option<VirtualDevice>,
}

impl EvdevBackend {
    fn new(kbm_enabled: bool) -> Result<Self> {
        let mouseboard = if kbm_enabled {
            let dev = uinput::build_mouseboard()?;
            println!("Mouseboard created.");
            Some(dev)
        } else {
            println!("Keyboard/mouse disabled (--no-kbm).");
            None
        };
        Ok(Self {
            pads: [None, None, None, None],
            ff: Default::default(),
            mouseboard,
        })
    }

    fn drain_ff(&mut self) {
        let Self { pads, ff, .. } = self;
        for slot in 0..fraypad_server_core::MAX_PLAYERS {
            let Some(device) = pads[slot].as_mut() else {
                continue;
            };
            let table = &mut ff[slot];

            let events: Vec<InputEvent> = match device.fetch_events() {
                Ok(iter) => iter.collect(),
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => continue,
                Err(e) => {
                    eprintln!("FF read error on player {} pad: {e}", slot + 1);
                    continue;
                }
            };

            for ev in events {
                match EventSummary::from(ev) {
                    EventSummary::UInput(uev, UInputCode::UI_FF_UPLOAD, _) => {
                        if let Ok(upload) = device.process_ff_upload(uev)
                            && let Ok(effect_id) = u16::try_from(upload.effect_id())
                            && let FFEffectKind::Rumble {
                                strong_magnitude,
                                weak_magnitude,
                            } = upload.effect().kind
                        {
                            table.effects.insert(
                                effect_id,
                                FfEffect {
                                    strong: strong_magnitude,
                                    weak: weak_magnitude,
                                    length_ms: upload.effect().replay.length,
                                },
                            );
                        }
                    }
                    EventSummary::UInput(uev, UInputCode::UI_FF_ERASE, _) => {
                        if let Ok(erase) = device.process_ff_erase(uev)
                            && let Ok(effect_id) = u16::try_from(erase.effect_id())
                        {
                            table.effects.remove(&effect_id);
                        }
                    }
                    EventSummary::ForceFeedback(_, code, value) => {
                        let id = code.0;
                        if value == 0 {
                            table.pending.push_back(Rumble {
                                strong: 0,
                                weak: 0,
                                duration_ms: 0,
                            });
                        } else if let Some(effect) = table.effects.get(&id) {
                            table.pending.push_back(Rumble {
                                strong: effect.strong,
                                weak: effect.weak,
                                duration_ms: u32::from(effect.length_ms),
                            });
                        }
                    }
                    _ => {}
                }
            }
        }
    }

    fn cleanup_all(&mut self) {
        self.neutralize_kbm();
        for slot in 0..fraypad_server_core::MAX_PLAYERS {
            if self.pads[slot].is_some() {
                self.neutralize_pad(slot);
                self.destroy_pad(slot);
            }
        }
    }
}

impl Backend for EvdevBackend {
    fn create_pad(&mut self, slot: usize) {
        match uinput::build_gamepad(slot) {
            Ok(device) => {
                if let Err(e) = fcntl(device.as_raw_fd(), F_SETFL(OFlag::O_NONBLOCK)) {
                    eprintln!("Failed to set player {} pad non-blocking: {e}", slot + 1);
                }
                self.pads[slot] = Some(device);
                self.ff[slot] = FfTable::default();
                println!("Player {} pad created.", slot + 1);
            }
            Err(e) => eprintln!("Failed to create pad for player {}: {e}", slot + 1),
        }
    }

    fn destroy_pad(&mut self, slot: usize) {
        if self.pads[slot].take().is_some() {
            self.ff[slot] = FfTable::default();
            println!("Player {} pad destroyed.", slot + 1);
        }
    }

    fn neutralize_pad(&mut self, slot: usize) {
        if let Some(device) = self.pads[slot].as_mut()
            && let Err(e) = device.emit(&uinput::neutral_events())
        {
            eprintln!("Failed to neutralize player {} pad: {e}", slot + 1);
        }
    }

    fn neutralize_kbm(&mut self) {
        if let Some(device) = self.mouseboard.as_mut()
            && let Err(e) = device.emit(&uinput::neutral_kbm_events())
        {
            eprintln!("Failed to neutralize mouseboard: {e}");
        }
    }

    fn emit(&mut self, target: Target, event: CoreEvent) {
        let ev = InputEvent::new(event.event_type, event.code, event.value);
        let sync = InputEvent::new(codes::EV_SYN, 0, 0);

        let device = match target {
            Target::Gamepad(slot) => self.pads[slot].as_mut(),
            Target::KeyboardMouse => self.mouseboard.as_mut(),
        };

        if let Some(device) = device
            && let Err(e) = device.emit(&[ev, sync])
        {
            eprintln!("Failed to emit event: {e}");
        }
    }

    fn poll_rumble(&mut self, slot: usize) -> Vec<Rumble> {
        self.ff[slot].pending.drain(..).collect()
    }
}

struct FraypadServer {
    _lock: File,
    core: ServerCore<EvdevBackend>,
    socket: UdpSocket,
    pair_listener: UnixListener,
    display_host: String,
    port: u16,
    server_key: [u8; 32],
    current_pin: String,
    last_pin_rotate: Instant,
}

impl Drop for FraypadServer {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(pair_socket_path());
    }
}

fn runtime_dir() -> PathBuf {
    std::env::var_os("XDG_RUNTIME_DIR")
        .filter(|s| !s.is_empty())
        .map_or_else(std::env::temp_dir, PathBuf::from)
}

fn instance_lock_path() -> PathBuf {
    runtime_dir().join("fraypad.lock")
}

fn pair_socket_path() -> PathBuf {
    runtime_dir().join("fraypad.sock")
}

fn acquire_instance_lock() -> Result<File> {
    let path = instance_lock_path();
    let mut file = OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(&path)
        .with_context(|| format!("Failed to open lockfile {}", path.display()))?;

    match file.try_lock() {
        Ok(()) => {
            let _ = file.set_len(0);
            let _ = file.seek(SeekFrom::Start(0));
            let _ = writeln!(file, "{}", std::process::id());
            Ok(file)
        }
        Err(TryLockError::WouldBlock) => {
            let mut pid = String::new();
            let _ = file.read_to_string(&mut pid);
            let pid = pid.trim();
            if pid.is_empty() {
                bail!(
                    "Another fraypad server is already running ({})",
                    path.display()
                );
            }
            bail!(
                "Another fraypad server is already running (PID {pid}, {})",
                path.display()
            );
        }
        Err(TryLockError::Error(e)) => {
            Err(e).with_context(|| format!("Failed to lock {}", path.display()))
        }
    }
}

fn detect_lan_ip() -> Option<std::net::IpAddr> {
    let probe = UdpSocket::bind("0.0.0.0:0").ok()?;
    probe.connect("1.1.1.1:80").ok()?;
    let ip = probe.local_addr().ok()?.ip();
    (!ip.is_loopback()).then_some(ip)
}

fn bind_udp_socket(bind_addr: &str, explicit_port: Option<u16>) -> Result<(UdpSocket, u16)> {
    if let Some(port) = explicit_port {
        let addr = format!("{bind_addr}:{port}");
        let socket = UdpSocket::bind(&addr)
            .with_context(|| format!("Failed to bind UDP socket on {addr}"))?;
        return Ok((socket, port));
    }

    for offset in 0..PORT_FALLBACK_COUNT {
        let port = DEFAULT_PORT + offset;
        let addr = format!("{bind_addr}:{port}");
        match UdpSocket::bind(&addr) {
            Ok(socket) => {
                if port != DEFAULT_PORT {
                    println!("Port {DEFAULT_PORT} is in use; using port {port} instead.");
                }
                return Ok((socket, port));
            }
            Err(e) if e.kind() == std::io::ErrorKind::AddrInUse => {}
            Err(e) => {
                return Err(e).with_context(|| format!("Failed to bind UDP socket on {addr}"));
            }
        }
    }

    let last_port = DEFAULT_PORT + PORT_FALLBACK_COUNT - 1;
    bail!(
        "All default UDP ports ({DEFAULT_PORT}-{last_port}) on {bind_addr} are in use; pass --port <PORT>."
    )
}

fn server_key_path() -> PathBuf {
    service::config_dir().join("fraypad").join("server.key")
}

fn load_or_create_server_key(rekey: bool) -> Result<[u8; 32]> {
    let path = server_key_path();
    if !rekey
        && let Ok(bytes) = std::fs::read(&path)
        && let Ok(key) = <[u8; 32]>::try_from(bytes.as_slice())
    {
        return Ok(key);
    }
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)
            .with_context(|| format!("Failed to create config dir {}", parent.display()))?;
    }
    let mut key = [0u8; 32];
    OsRng.fill_bytes(&mut key);
    std::fs::write(&path, key)
        .with_context(|| format!("Failed to write server key {}", path.display()))?;
    let _ = std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600));
    Ok(key)
}

fn encode_base64_url(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    let mut out = String::with_capacity((bytes.len() * 4).div_ceil(3));
    for chunk in bytes.chunks(3) {
        let b0 = usize::from(chunk[0]);
        let b1 = usize::from(*chunk.get(1).unwrap_or(&0));
        let b2 = usize::from(*chunk.get(2).unwrap_or(&0));
        out.push(TABLE[b0 >> 2] as char);
        out.push(TABLE[((b0 & 0x03) << 4) | (b1 >> 4)] as char);
        if chunk.len() > 1 {
            out.push(TABLE[((b1 & 0x0f) << 2) | (b2 >> 6)] as char);
        }
        if chunk.len() > 2 {
            out.push(TABLE[b2 & 0x3f] as char);
        }
    }
    out
}

fn generate_pin() -> String {
    let n = OsRng.next_u32() % 1_000_000;
    format!("{n:06}")
}

fn render_qr_block(host_display: &str, port: u16, key_b64: &str) {
    let uri = format!("fraypad://{host_display}:{port}/{key_b64}");
    if let Ok(code) = QrCode::new(uri.as_bytes()) {
        let rendered = code
            .render::<unicode::Dense1x2>()
            .dark_color(unicode::Dense1x2::Light)
            .light_color(unicode::Dense1x2::Dark)
            .quiet_zone(true)
            .build();
        println!("\nScan QR in Fraypad (or enter PIN below):\n{rendered}");
    }
}

fn print_pairing_info(host_display: &str, port: u16, key: &[u8; 32], pin: &str, clear: bool) {
    if clear && std::io::stdout().is_terminal() {
        print!("\x1b[3J\x1b[2J\x1b[H");
        let _ = std::io::stdout().flush();
        println!("Server listening on {host_display}:{port}");
    }
    render_qr_block(host_display, port, &encode_base64_url(key));
    println!("Pairing PIN: {pin} (rotates every 5m)\n");
}

fn format_pair_payload(
    host_display: &str,
    port: u16,
    key: &[u8; 32],
    pin: &str,
    remaining_secs: u64,
) -> String {
    format!(
        "{host_display}\t{port}\t{}\t{pin}\t{remaining_secs}\n",
        encode_base64_url(key)
    )
}

fn parse_pair_payload(raw: &str) -> Result<(String, u16, String, String, u64)> {
    let parts: Vec<&str> = raw.trim_end_matches(['\r', '\n']).split('\t').collect();
    if parts.len() != 5 {
        bail!("Invalid pairing response from running fraypad server");
    }
    let port = parts[1]
        .parse::<u16>()
        .context("Invalid port in pairing response")?;
    let remaining_secs = parts[4]
        .parse::<u64>()
        .context("Invalid TTL in pairing response")?;
    Ok((
        parts[0].to_string(),
        port,
        parts[2].to_string(),
        parts[3].to_string(),
        remaining_secs,
    ))
}

fn show_running_pair_info() -> Result<()> {
    let sock_path = pair_socket_path();
    let mut stream = match UnixStream::connect(&sock_path) {
        Ok(s) => s,
        Err(e) if matches!(e.kind(), ErrorKind::NotFound | ErrorKind::ConnectionRefused) => {
            bail!(
                "No running fraypad server found. Start 'fraypad' or 'systemctl --user start fraypad' first."
            );
        }
        Err(e) => {
            return Err(e).with_context(|| format!("Failed to connect to {}", sock_path.display()));
        }
    };

    let mut raw = String::new();
    stream
        .read_to_string(&mut raw)
        .context("Failed to read pairing info from fraypad server")?;
    let (host, port, key_b64, pin, remaining_secs) = parse_pair_payload(&raw)?;

    println!("Server listening on {host}:{port}");
    render_qr_block(&host, port, &key_b64);
    println!(
        "Pairing PIN: {pin} (rotates in {}m {:02}s)\n",
        remaining_secs / 60,
        remaining_secs % 60
    );
    Ok(())
}

impl FraypadServer {
    fn new(
        bind_addr: &str,
        explicit_port: Option<u16>,
        kbm_enabled: bool,
        discover_enabled: bool,
        rekey: bool,
    ) -> Result<Self> {
        let lock = acquire_instance_lock()?;
        udev::ensure_uinput_access()?;
        let server_key = load_or_create_server_key(rekey)?;
        let pin = generate_pin();
        let (socket, port) = bind_udp_socket(bind_addr, explicit_port)?;
        socket
            .set_nonblocking(true)
            .context("Failed to set socket non-blocking.")?;

        println!("Welcome to Fraypad server! Building virtual devices...");
        let backend = EvdevBackend::new(kbm_enabled)?;
        let host = std::fs::read_to_string("/proc/sys/kernel/hostname")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "fraypad-linux".to_string());
        let core = ServerCore::new(
            backend,
            Config {
                listen_port: port,
                kbm_enabled,
                discover_enabled,
                server_key,
                ..Config::default()
            },
        )
        .with_server_name(&host)
        .with_pairing_pin(&pin);

        let display_host = if bind_addr == DEFAULT_BIND
            && let Some(lan_ip) = detect_lan_ip()
        {
            println!("Server listening on {lan_ip}:{port} (bound to {bind_addr}:{port})");
            if discover_enabled {
                println!("Scan LAN in the Fraypad app, or enter {lan_ip}:{port} manually.");
            } else {
                println!(
                    "LAN discovery disabled (--no-discover); enter {lan_ip}:{port} or scan QR."
                );
            }
            lan_ip.to_string()
        } else {
            println!("Server listening on {bind_addr}:{port}");
            bind_addr.to_string()
        };

        let sock_path = pair_socket_path();
        let _ = std::fs::remove_file(&sock_path);
        let pair_listener = UnixListener::bind(&sock_path)
            .with_context(|| format!("Failed to bind control socket {}", sock_path.display()))?;
        let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o600));
        pair_listener
            .set_nonblocking(true)
            .context("Failed to set control socket non-blocking.")?;

        print_pairing_info(&display_host, port, &server_key, &pin, false);

        Ok(Self {
            _lock: lock,
            core,
            socket,
            pair_listener,
            display_host,
            port,
            server_key,
            current_pin: pin,
            last_pin_rotate: Instant::now(),
        })
    }

    fn send_replies(&self, replies: &[Reply]) {
        for reply in replies {
            if let Err(e) = self.socket.send_to(reply.as_bytes(), reply.to)
                && e.kind() != std::io::ErrorKind::WouldBlock
            {
                eprintln!("UDP send error to {}: {e}", reply.to);
            }
        }
    }

    fn refresh_display_host(&mut self) {
        if self.display_host == DEFAULT_BIND
            && let Some(lan_ip) = detect_lan_ip()
        {
            self.display_host = lan_ip.to_string();
        }
    }

    fn drain_pair_requests(&mut self, now: Instant) {
        self.refresh_display_host();
        let remaining_secs = PIN_ROTATE_INTERVAL
            .saturating_sub(now.saturating_duration_since(self.last_pin_rotate))
            .as_secs();
        let payload = format_pair_payload(
            &self.display_host,
            self.port,
            &self.server_key,
            &self.current_pin,
            remaining_secs,
        );

        loop {
            match self.pair_listener.accept() {
                Ok((mut stream, _)) => {
                    let _ = stream.write_all(payload.as_bytes());
                }
                Err(e) if e.kind() == ErrorKind::WouldBlock => break,
                Err(e) => {
                    eprintln!("Control socket accept error: {e}");
                    break;
                }
            }
        }
    }

    fn run(&mut self) -> Result<()> {
        let mut buf = [0u8; 128];
        let interval = self.core.housekeep_interval();
        let mut last_housekeep = Instant::now();

        while !SHUTDOWN.load(Ordering::Relaxed) {
            let now = Instant::now();
            let remaining = interval.saturating_sub(now.saturating_duration_since(last_housekeep));
            let timeout = PollTimeout::try_from(remaining.as_millis()).unwrap_or(PollTimeout::MAX);

            let mut poll_fds = Vec::with_capacity(2 + fraypad_server_core::MAX_PLAYERS);
            poll_fds.push(PollFd::new(self.socket.as_fd(), PollFlags::POLLIN));
            poll_fds.push(PollFd::new(self.pair_listener.as_fd(), PollFlags::POLLIN));
            for pad in self.core.backend().pads.iter().flatten() {
                poll_fds.push(PollFd::new(pad.as_fd(), PollFlags::POLLIN));
            }

            match poll(&mut poll_fds, timeout) {
                Ok(_) | Err(Errno::EINTR) => {}
                Err(e) => return Err(e).context("poll error"),
            }

            if SHUTDOWN.load(Ordering::Relaxed) {
                break;
            }

            self.core.backend_mut().drain_ff();
            let rumble_replies = self.core.flush_rumble();
            self.send_replies(&rumble_replies);

            loop {
                match self.socket.recv_from(&mut buf) {
                    Ok((len, src_addr)) => {
                        let replies =
                            self.core
                                .handle_datagram(&buf[..len], src_addr, Instant::now());
                        self.send_replies(&replies);
                    }
                    Err(ref e) if e.kind() == ErrorKind::WouldBlock => break,
                    Err(e) => return Err(e).context("UDP read error"),
                }
            }

            let now = Instant::now();
            if now.duration_since(last_housekeep) >= interval {
                last_housekeep = now;
                let replies = self.core.housekeep(now);
                self.send_replies(&replies);
            }
            if now.duration_since(self.last_pin_rotate) >= PIN_ROTATE_INTERVAL {
                self.last_pin_rotate = now;
                self.refresh_display_host();
                let new_pin = generate_pin();
                self.current_pin.clone_from(&new_pin);
                self.core.set_pairing_pin(Some(new_pin.clone()));
                print_pairing_info(
                    &self.display_host,
                    self.port,
                    &self.server_key,
                    &new_pin,
                    true,
                );
            }
            self.drain_pair_requests(now);
        }

        println!("\nShutting down...");
        self.core.backend_mut().cleanup_all();
        Ok(())
    }
}

enum CliCommand {
    Run(CliArgs),
    Pair,
    InstallRule { elevated: bool },
    UninstallRule { elevated: bool },
    InstallService,
    UninstallService,
}

struct CliArgs {
    bind: String,
    port: Option<u16>,
    kbm_enabled: bool,
    discover_enabled: bool,
    rekey: bool,
}

fn ensure_no_extra_args(subcommand: &str, args: &mut impl Iterator<Item = String>) -> Result<()> {
    if let Some(arg) = args.next() {
        if matches!(arg.as_str(), "-h" | "--help") {
            println!("Usage: fraypad {subcommand}");
            std::process::exit(0);
        }
        bail!("Unknown argument '{arg}' for '{subcommand}'. Pass --help for usage.");
    }
    Ok(())
}

fn parse_elevated_flag(subcommand: &str, args: &mut impl Iterator<Item = String>) -> Result<bool> {
    let mut elevated = false;
    for arg in args {
        match arg.as_str() {
            "--elevated" => elevated = true,
            "-h" | "--help" => {
                println!("Usage: fraypad {subcommand}");
                std::process::exit(0);
            }
            other => bail!("Unknown argument '{other}' for '{subcommand}'. Pass --help for usage."),
        }
    }
    Ok(elevated)
}

fn parse_args() -> Result<Option<CliCommand>> {
    let mut bind = DEFAULT_BIND.to_string();
    let mut port = None;
    let mut kbm_enabled = true;
    let mut discover_enabled = true;
    let mut rekey = false;
    let mut args = std::env::args().skip(1).peekable();

    match args.peek().map(String::as_str) {
        Some("pair") => {
            args.next();
            ensure_no_extra_args("pair", &mut args)?;
            return Ok(Some(CliCommand::Pair));
        }
        Some("install-rule") => {
            args.next();
            let elevated = parse_elevated_flag("install-rule", &mut args)?;
            return Ok(Some(CliCommand::InstallRule { elevated }));
        }
        Some("uninstall-rule") => {
            args.next();
            let elevated = parse_elevated_flag("uninstall-rule", &mut args)?;
            return Ok(Some(CliCommand::UninstallRule { elevated }));
        }
        Some("install-service") => {
            args.next();
            ensure_no_extra_args("install-service", &mut args)?;
            return Ok(Some(CliCommand::InstallService));
        }
        Some("uninstall-service") => {
            args.next();
            ensure_no_extra_args("uninstall-service", &mut args)?;
            return Ok(Some(CliCommand::UninstallService));
        }
        _ => {}
    }

    while let Some(arg) = args.next() {
        match arg.as_str() {
            "-h" | "--help" => {
                println!(
                    "fraypad {}\n\nUsage: fraypad [OPTIONS]\n       fraypad <COMMAND>\n\nCommands:\n  pair               Print QR code and pairing PIN for the running server\n  install-rule       Install udev rule for /dev/uinput access\n  uninstall-rule     Remove the installed /dev/uinput udev rule\n  install-service    Install and enable systemd user service\n  uninstall-service  Disable and remove systemd user service\n\nOptions:\n  -b, --bind <ADDR>    IP address to bind [default: {DEFAULT_BIND}]\n  -p, --port <PORT>    UDP port to listen on [default: {DEFAULT_PORT}]\n      --no-kbm         Disable virtual keyboard and mouse (gamepad-only)\n      --gamepad-only   Alias for --no-kbm\n      --no-discover    Disable LAN Discover/Announce broadcasts\n      --rekey          Regenerate the persistent server pairing key\n  -h, --help           Print help\n  -V, --version        Print version",
                    env!("CARGO_PKG_VERSION")
                );
                return Ok(None);
            }
            "-V" | "--version" => {
                println!("fraypad {}", env!("CARGO_PKG_VERSION"));
                return Ok(None);
            }
            "-b" | "--bind" => {
                bind = args.next().context("Missing value for --bind")?;
            }
            "-p" | "--port" => {
                let raw = args.next().context("Missing value for --port")?;
                port = Some(
                    raw.parse::<u16>()
                        .with_context(|| format!("Invalid port '{raw}'"))?,
                );
            }
            "--no-kbm" | "--gamepad-only" => {
                kbm_enabled = false;
            }
            "--no-discover" => {
                discover_enabled = false;
            }
            "--rekey" => {
                rekey = true;
            }
            other => bail!("Unknown argument '{other}'. Pass --help for usage."),
        }
    }

    Ok(Some(CliCommand::Run(CliArgs {
        bind,
        port,
        kbm_enabled,
        discover_enabled,
        rekey,
    })))
}

fn main() -> Result<()> {
    let Some(cmd) = parse_args()? else {
        return Ok(());
    };

    match cmd {
        CliCommand::Pair => show_running_pair_info(),
        CliCommand::InstallRule { elevated } => udev::install_rule(elevated),
        CliCommand::UninstallRule { elevated } => udev::uninstall_rule(elevated),
        CliCommand::InstallService => service::install_service(),
        CliCommand::UninstallService => service::uninstall_service(),
        CliCommand::Run(cli) => {
            service::heal_stale_service_path();
            // SAFETY: `handle_shutdown` only performs an async-signal-safe atomic store.
            unsafe {
                let _ = signal(Signal::SIGINT, SigHandler::Handler(handle_shutdown));
                let _ = signal(Signal::SIGTERM, SigHandler::Handler(handle_shutdown));
            }

            FraypadServer::new(
                &cli.bind,
                cli.port,
                cli.kbm_enabled,
                cli.discover_enabled,
                cli.rekey,
            )?
            .run()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pair_payload_round_trips() {
        let key = [0x42u8; 32];
        let raw = format_pair_payload("192.168.1.50", 54321, &key, "042918", 275);
        let (host, port, key_b64, pin, ttl) = parse_pair_payload(&raw).unwrap();
        assert_eq!(host, "192.168.1.50");
        assert_eq!(port, 54321);
        assert_eq!(key_b64, encode_base64_url(&key));
        assert_eq!(pin, "042918");
        assert_eq!(ttl, 275);
    }

    #[test]
    fn parse_pair_payload_rejects_malformed_input() {
        assert!(parse_pair_payload("192.168.1.50\t54321\n").is_err());
        assert!(parse_pair_payload("host\tnotaport\tkey\t123456\t10\n").is_err());
    }
}
