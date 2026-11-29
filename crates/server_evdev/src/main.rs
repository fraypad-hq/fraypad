//! Linux `uinput`/`evdev` UDP server binary for Fraypad.

mod uinput;

use std::collections::{HashMap, VecDeque};
use std::net::UdpSocket;
use std::os::fd::{AsFd, AsRawFd};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

use anyhow::{Context, Result, bail};
use evdev::{EventSummary, FFEffectKind, InputEvent, UInputCode, uinput::VirtualDevice};
use fraypad_protocol::codes;
use fraypad_server_core::{
    Backend, Config, InputEvent as CoreEvent, Reply, Rumble, ServerCore, Target,
};
use nix::errno::Errno;
use nix::fcntl::{F_SETFL, OFlag, fcntl};
use nix::poll::{PollFd, PollFlags, PollTimeout, poll};
use nix::sys::signal::{SigHandler, Signal, signal};

const DEFAULT_BIND: &str = "0.0.0.0";
const DEFAULT_PORT: u16 = 54321;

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
    mouseboard: VirtualDevice,
}

impl EvdevBackend {
    fn new() -> Result<Self> {
        let mouseboard = uinput::build_mouseboard()?;
        println!("Mouseboard created.");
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

    fn emit(&mut self, target: Target, event: CoreEvent) {
        let ev = InputEvent::new(event.event_type, event.code, event.value);
        let sync = InputEvent::new(codes::EV_SYN, 0, 0);

        let device = match target {
            Target::Gamepad(slot) => self.pads[slot].as_mut(),
            Target::KeyboardMouse => Some(&mut self.mouseboard),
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
    core: ServerCore<EvdevBackend>,
    socket: UdpSocket,
}

impl FraypadServer {
    fn new(bind_addr: &str, port: u16) -> Result<Self> {
        println!("Welcome to Fraypad server! Building virtual devices...");

        let backend = EvdevBackend::new()?;
        let host = std::fs::read_to_string("/proc/sys/kernel/hostname")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "fraypad-linux".to_string());
        let core = ServerCore::new(
            backend,
            Config {
                listen_port: port,
                ..Config::default()
            },
        )
        .with_server_name(&host);

        let addr = format!("{bind_addr}:{port}");
        let socket = UdpSocket::bind(&addr)
            .with_context(|| format!("Failed to bind UDP socket on {addr}"))?;
        socket
            .set_nonblocking(true)
            .context("Failed to set socket non-blocking.")?;
        println!("Server listening on {addr}");

        Ok(Self { core, socket })
    }

    fn send_replies(&self, replies: &[Reply]) {
        let mut buf = [0u8; fraypad_protocol::MAX_ANNOUNCE_SIZE];
        for reply in replies {
            if let Err(e) = self.socket.send_to(reply.write_bytes(&mut buf), reply.to)
                && e.kind() != std::io::ErrorKind::WouldBlock
            {
                eprintln!("UDP send error to {}: {e}", reply.to);
            }
        }
    }

    fn run(&mut self) -> Result<()> {
        let mut buf = [0u8; 64];
        let interval = self.core.housekeep_interval();
        let mut last_housekeep = Instant::now();

        while !SHUTDOWN.load(Ordering::Relaxed) {
            let now = Instant::now();
            let remaining = interval.saturating_sub(now.saturating_duration_since(last_housekeep));
            let timeout = PollTimeout::try_from(remaining.as_millis()).unwrap_or(PollTimeout::MAX);

            let mut poll_fds = Vec::with_capacity(1 + fraypad_server_core::MAX_PLAYERS);
            poll_fds.push(PollFd::new(self.socket.as_fd(), PollFlags::POLLIN));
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
                    Err(ref e) if e.kind() == std::io::ErrorKind::WouldBlock => break,
                    Err(e) => return Err(e).context("UDP read error"),
                }
            }

            let now = Instant::now();
            if now.duration_since(last_housekeep) >= interval {
                last_housekeep = now;
                let replies = self.core.housekeep(now);
                self.send_replies(&replies);
            }
        }

        println!("\nShutting down...");
        self.core.backend_mut().cleanup_all();
        Ok(())
    }
}

struct CliArgs {
    bind: String,
    port: u16,
}

fn parse_args() -> Result<Option<CliArgs>> {
    let mut bind = DEFAULT_BIND.to_string();
    let mut port = DEFAULT_PORT;
    let mut args = std::env::args().skip(1);

    while let Some(arg) = args.next() {
        match arg.as_str() {
            "-h" | "--help" => {
                println!(
                    "fraypad {}\n\nUsage: fraypad [OPTIONS]\n\nOptions:\n  -b, --bind <ADDR>  IP address to bind [default: {DEFAULT_BIND}]\n  -p, --port <PORT>  UDP port to listen on [default: {DEFAULT_PORT}]\n  -h, --help         Print help\n  -V, --version      Print version",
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
                port = raw
                    .parse::<u16>()
                    .with_context(|| format!("Invalid port '{raw}'"))?;
            }
            other => bail!("Unknown argument '{other}'. Pass --help for usage."),
        }
    }

    Ok(Some(CliArgs { bind, port }))
}

fn main() -> Result<()> {
    let Some(cli) = parse_args()? else {
        return Ok(());
    };

    // SAFETY: `handle_shutdown` only performs an async-signal-safe atomic store.
    unsafe {
        let _ = signal(Signal::SIGINT, SigHandler::Handler(handle_shutdown));
        let _ = signal(Signal::SIGTERM, SigHandler::Handler(handle_shutdown));
    }

    FraypadServer::new(&cli.bind, cli.port)?.run()
}
