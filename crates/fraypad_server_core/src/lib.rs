//! Backend-agnostic session, routing, and force-feedback logic for Fraypad servers.
//!
//! Drive [`ServerCore`] from any UDP event loop and implement [`Backend`] for
//! the host virtual input subsystem (such as Linux `uinput`).
//!
//! # Example
//!
//! ```
//! use std::net::{IpAddr, Ipv4Addr, SocketAddr};
//! use std::time::Instant;
//! use fraypad_protocol::{DIR_C2S, Packet, PacketKind, seal_packet};
//! use fraypad_server_core::{Backend, Config, InputEvent, Rumble, ServerCore, Target};
//!
//! struct NoopBackend;
//! impl Backend for NoopBackend {
//!     fn create_pad(&mut self, _slot: usize) {}
//!     fn destroy_pad(&mut self, _slot: usize) {}
//!     fn neutralize_pad(&mut self, _slot: usize) {}
//!     fn emit(&mut self, _target: Target, _event: InputEvent) {}
//!     fn poll_rumble(&mut self, _slot: usize) -> Vec<Rumble> { Vec::new() }
//! }
//!
//! let config = Config::default();
//! let mut core = ServerCore::new(NoopBackend, config);
//! let addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 40000);
//! let hello = seal_packet(&config.server_key, DIR_C2S, 1, Packet::new(PacketKind::Hello));
//! let replies = core.handle_datagram(&hello, addr, Instant::now());
//! assert_eq!(replies[0].packet.kind(), Some(PacketKind::Welcome));
//! ```

use std::collections::VecDeque;
use std::net::SocketAddr;
use std::time::{Duration, Instant};

use chacha20poly1305::aead::OsRng;
use fraypad_protocol::{
    DIR_C2S, DIR_S2C, ENCRYPTED_PACKET_SIZE, MAX_ANNOUNCE_NAME_LEN, PAIR_RESP_SIZE, Packet,
    PacketKind, RejectReason, ReplayWindow, SERVER_ID_LEN, codes, decode_pair_req, encode_announce,
    open_packet, seal_packet, seal_pair_resp, server_fingerprint, truncate_utf8, welcome_caps,
};
use x25519_dalek::{EphemeralSecret, PublicKey};

/// Maximum number of concurrent gamepad slots supported by the protocol.
pub const MAX_PLAYERS: usize = 4;

/// Maximum number of `PairReq` attempts accepted per server run.
pub const MAX_PAIR_ATTEMPTS_PER_RUN: u32 = 20;

/// Force-feedback rumble event read from a virtual gamepad.
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub struct Rumble {
    /// Low-frequency (strong) motor magnitude (`0..=65535`).
    pub strong: u16,
    /// High-frequency (weak) motor magnitude (`0..=65535`).
    pub weak: u16,
    /// Effect duration in milliseconds (`0` = play until stopped).
    pub duration_ms: u32,
}

/// Decoded input event ready to be emitted to a virtual device.
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub struct InputEvent {
    /// `evdev` event type (e.g. `EV_KEY`, `EV_ABS`, `EV_REL`).
    pub event_type: u16,
    /// `evdev` key, button, or axis code.
    pub code: u16,
    /// Event value.
    pub value: i32,
}

/// Destination virtual device for an [`InputEvent`].
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub enum Target {
    /// Player-specific virtual gamepad (`0..MAX_PLAYERS`).
    Gamepad(usize),
    /// Shared virtual keyboard and mouse device.
    KeyboardMouse,
}

/// Platform virtual-device backend driven by [`ServerCore`].
pub trait Backend {
    /// Allocates and registers the virtual gamepad for `slot`.
    fn create_pad(&mut self, slot: usize);

    /// Tears down the virtual gamepad for `slot`.
    fn destroy_pad(&mut self, slot: usize);

    /// Resets all buttons and axes on `slot` to neutral before teardown.
    fn neutralize_pad(&mut self, slot: usize);

    /// Releases any held keys or mouse buttons on the shared keyboard/mouse device.
    fn neutralize_kbm(&mut self) {}

    /// Emits a single input event to `target`.
    fn emit(&mut self, target: Target, event: InputEvent);

    /// Drains any pending force-feedback rumble events for `slot`.
    fn poll_rumble(&mut self, slot: usize) -> Vec<Rumble>;
}

/// Timing, network, and security configuration for [`ServerCore`].
#[derive(Debug, Copy, Clone)]
pub struct Config {
    /// Duration of inactivity before a client session is evicted.
    pub client_timeout: Duration,
    /// Interval between periodic housekeeping sweeps.
    pub housekeep_interval: Duration,
    /// UDP port advertised in [`PacketKind::Announce`] discovery replies.
    pub listen_port: u16,
    /// Whether virtual keyboard and mouse input is enabled.
    pub kbm_enabled: bool,
    /// Whether LAN `Discover`/`Announce` replies are enabled.
    pub discover_enabled: bool,
    /// 32-byte symmetric key used for `ChaCha20-Poly1305` packet authentication/encryption.
    pub server_key: [u8; 32],
}

impl Default for Config {
    fn default() -> Self {
        Self {
            client_timeout: Duration::from_millis(2500),
            housekeep_interval: Duration::from_millis(250),
            listen_port: 54321,
            kbm_enabled: true,
            discover_enabled: true,
            server_key: [0u8; 32],
        }
    }
}

#[derive(Debug, Copy, Clone)]
struct Session {
    last_seen: Instant,
    last_seq: [u16; 2],
    replay: ReplayWindow,
}

struct SessionTable {
    slots: [Option<Session>; MAX_PLAYERS],
    addrs: [Option<SocketAddr>; MAX_PLAYERS],
}

impl SessionTable {
    const fn new() -> Self {
        Self {
            slots: [None; MAX_PLAYERS],
            addrs: [None; MAX_PLAYERS],
        }
    }

    fn slot_of(&self, addr: SocketAddr) -> Option<usize> {
        self.addrs.iter().position(|a| *a == Some(addr))
    }

    fn assign(&mut self, addr: SocketAddr, now: Instant, hello_seq: u64) -> Option<usize> {
        let mut replay = ReplayWindow::new();
        let _ = replay.check_and_accept(hello_seq);
        if let Some(slot) = self.slot_of(addr) {
            if let Some(session) = self.slots[slot].as_mut() {
                session.last_seq = [0; 2];
                session.last_seen = now;
                session.replay = replay;
            }
            return Some(slot);
        }
        let slot = self.slots.iter().position(Option::is_none)?;
        self.slots[slot] = Some(Session {
            last_seen: now,
            last_seq: [0; 2],
            replay,
        });
        self.addrs[slot] = Some(addr);
        Some(slot)
    }

    fn check_replay(&mut self, slot: usize, seq: u64) -> bool {
        self.slots[slot]
            .as_mut()
            .is_some_and(|session| session.replay.check_and_accept(seq))
    }

    fn touch(&mut self, addr: SocketAddr, now: Instant) -> bool {
        match self.slot_of(addr) {
            Some(slot) => {
                if let Some(session) = self.slots[slot].as_mut() {
                    session.last_seen = now;
                }
                true
            }
            None => false,
        }
    }

    fn release(&mut self, addr: SocketAddr) -> Option<usize> {
        let slot = self.slot_of(addr)?;
        self.slots[slot] = None;
        self.addrs[slot] = None;
        Some(slot)
    }

    const fn check_seq(&mut self, slot: usize, route: usize, seq: u16) -> bool {
        let Some(session) = self.slots[slot].as_mut() else {
            return false;
        };
        let last = &mut session.last_seq[route];
        let diff = seq.wrapping_sub(*last);
        if diff == 0 || diff >= 32768 {
            return false;
        }
        *last = seq;
        true
    }

    fn evict_expired(&mut self, now: Instant, timeout: Duration) -> Vec<usize> {
        let mut evicted = Vec::new();
        for slot in 0..MAX_PLAYERS {
            let expired = self.slots[slot]
                .is_some_and(|s| now.saturating_duration_since(s.last_seen) > timeout);
            if expired {
                self.slots[slot] = None;
                self.addrs[slot] = None;
                evicted.push(slot);
            }
        }
        evicted
    }

    const fn addr_of(&self, slot: usize) -> Option<SocketAddr> {
        self.addrs[slot]
    }

    fn active_count(&self) -> u16 {
        let count = self.slots.iter().filter(|s| s.is_some()).count();
        u16::try_from(count).unwrap_or(u16::MAX)
    }
}

/// Outbound UDP packet queued for delivery to a client.
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub struct Reply {
    /// Destination client socket address.
    pub to: SocketAddr,
    /// Unencrypted header/payload packet (for inspection/testing).
    pub packet: Packet,
    data: [u8; PAIR_RESP_SIZE],
    len: u8,
}

impl Reply {
    fn encrypted(to: SocketAddr, key: &[u8; 32], seq: u64, packet: Packet) -> Self {
        let sealed = seal_packet(key, DIR_S2C, seq, packet);
        let mut data = [0u8; PAIR_RESP_SIZE];
        data[..ENCRYPTED_PACKET_SIZE].copy_from_slice(&sealed);
        Self {
            to,
            packet,
            data,
            len: u8::try_from(ENCRYPTED_PACKET_SIZE).unwrap_or(0),
        }
    }

    fn raw(to: SocketAddr, packet: Packet, bytes: &[u8]) -> Self {
        let mut data = [0u8; PAIR_RESP_SIZE];
        let copy_len = bytes.len().min(PAIR_RESP_SIZE);
        data[..copy_len].copy_from_slice(&bytes[..copy_len]);
        Self {
            to,
            packet,
            data,
            len: u8::try_from(copy_len).unwrap_or(0),
        }
    }

    /// Returns the serialized wire bytes for this reply.
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        &self.data[..usize::from(self.len)]
    }
}

/// Stateful Fraypad server core managing client sessions and input routing.
pub struct ServerCore<B: Backend> {
    backend: B,
    sessions: SessionTable,
    config: Config,
    server_id: [u8; SERVER_ID_LEN],
    server_name: [u8; MAX_ANNOUNCE_NAME_LEN],
    server_name_len: u8,
    pairing_pin: Option<String>,
    pair_attempts: VecDeque<Instant>,
    total_pair_attempts: u32,
    recent_hellos: VecDeque<(u64, Instant)>,
    tx_seq: u64,
}

impl<B: Backend> ServerCore<B> {
    /// Creates a new [`ServerCore`] wrapping `backend` with the given `config`.
    #[must_use]
    pub fn new(backend: B, config: Config) -> Self {
        let server_id = server_fingerprint(&config.server_key);
        Self {
            backend,
            sessions: SessionTable::new(),
            config,
            server_id,
            server_name: [0; MAX_ANNOUNCE_NAME_LEN],
            server_name_len: 0,
            pairing_pin: None,
            pair_attempts: VecDeque::new(),
            total_pair_attempts: 0,
            recent_hellos: VecDeque::new(),
            tx_seq: 1,
        }
    }

    /// Sets the 6-digit PIN accepted for `PairReq` key-exchange requests.
    pub fn set_pairing_pin(&mut self, pin: Option<String>) {
        self.pairing_pin = pin;
    }

    /// Builder-style variant of [`Self::set_pairing_pin`].
    #[must_use]
    pub fn with_pairing_pin(mut self, pin: impl Into<String>) -> Self {
        self.set_pairing_pin(Some(pin.into()));
        self
    }

    fn next_tx_seq(&mut self) -> u64 {
        let seq = self.tx_seq;
        self.tx_seq = self.tx_seq.wrapping_add(1).max(1);
        seq
    }

    fn reply_encrypted(&mut self, to: SocketAddr, packet: Packet) -> Reply {
        let seq = self.next_tx_seq();
        Reply::encrypted(to, &self.config.server_key, seq, packet)
    }

    /// Sets the human-readable server name advertised in discovery replies
    /// (truncated on a UTF-8 boundary to [`MAX_ANNOUNCE_NAME_LEN`] bytes).
    pub fn set_server_name(&mut self, name: &str) {
        let truncated = truncate_utf8(name, MAX_ANNOUNCE_NAME_LEN).as_bytes();
        self.server_name[..truncated.len()].copy_from_slice(truncated);
        self.server_name_len = u8::try_from(truncated.len()).unwrap_or(0);
    }

    /// Builder-style variant of [`Self::set_server_name`].
    #[must_use]
    pub fn with_server_name(mut self, name: &str) -> Self {
        self.set_server_name(name);
        self
    }

    /// Returns a shared reference to the underlying [`Backend`].
    #[must_use]
    pub const fn backend(&self) -> &B {
        &self.backend
    }

    /// Returns a mutable reference to the underlying [`Backend`].
    pub const fn backend_mut(&mut self) -> &mut B {
        &mut self.backend
    }

    /// Returns the configured inactivity timeout before client eviction.
    #[must_use]
    pub const fn client_timeout(&self) -> Duration {
        self.config.client_timeout
    }

    /// Returns the configured periodic housekeeping interval.
    #[must_use]
    pub const fn housekeep_interval(&self) -> Duration {
        self.config.housekeep_interval
    }

    /// Processes a raw UDP datagram from `from` at timestamp `now` and returns replies.
    pub fn handle_datagram(&mut self, bytes: &[u8], from: SocketAddr, now: Instant) -> Vec<Reply> {
        if let Some(packet) = Packet::from_bytes(bytes) {
            return match packet.kind() {
                Some(PacketKind::Discover) if self.config.discover_enabled => {
                    self.on_discover(from)
                }
                _ => Vec::new(),
            };
        }

        if let Some(client_pk) = decode_pair_req(bytes) {
            return self.on_pair_req(client_pk, from, now);
        }

        let Some((seq, packet)) = open_packet(&self.config.server_key, DIR_C2S, bytes) else {
            return Vec::new();
        };

        match packet.kind() {
            Some(PacketKind::Hello) => self.on_hello(seq, from, now),
            Some(PacketKind::Bye) => self.on_bye(seq, from),
            Some(PacketKind::Heartbeat) => self.on_heartbeat(seq, packet, from, now),
            Some(PacketKind::Input) => self.on_input(seq, packet, from, now),
            _ => Vec::new(),
        }
    }

    fn on_discover(&self, from: SocketAddr) -> Vec<Reply> {
        let name_len = usize::from(self.server_name_len).min(MAX_ANNOUNCE_NAME_LEN);
        let name = core::str::from_utf8(&self.server_name[..name_len]).unwrap_or("");
        let encoded = encode_announce(
            self.sessions.active_count(),
            self.config.listen_port,
            self.server_id,
            name,
        );
        let header = Packet::announce(self.sessions.active_count(), self.config.listen_port);
        vec![Reply::raw(from, header, &encoded)]
    }

    fn on_pair_req(&mut self, client_pk: [u8; 32], from: SocketAddr, now: Instant) -> Vec<Reply> {
        let Some(pin) = self.pairing_pin.as_deref() else {
            return Vec::new();
        };
        if self.total_pair_attempts >= MAX_PAIR_ATTEMPTS_PER_RUN {
            return Vec::new();
        }
        let window = Duration::from_secs(60);
        while self
            .pair_attempts
            .front()
            .is_some_and(|t| now.saturating_duration_since(*t) > window)
        {
            self.pair_attempts.pop_front();
        }
        if self.pair_attempts.len() >= 5 {
            return Vec::new();
        }
        self.pair_attempts.push_back(now);
        self.total_pair_attempts += 1;

        let server_secret = EphemeralSecret::random_from_rng(OsRng);
        let server_pk = PublicKey::from(&server_secret);
        let shared = server_secret.diffie_hellman(&PublicKey::from(client_pk));
        let resp = seal_pair_resp(
            shared.as_bytes(),
            pin,
            server_pk.as_bytes(),
            &self.config.server_key,
        );
        vec![Reply::raw(from, Packet::new(PacketKind::PairResp), &resp)]
    }

    fn on_hello(&mut self, seq: u64, from: SocketAddr, now: Instant) -> Vec<Reply> {
        let ttl = self.config.client_timeout;
        while self
            .recent_hellos
            .front()
            .is_some_and(|(_, t)| now.saturating_duration_since(*t) > ttl)
        {
            self.recent_hellos.pop_front();
        }
        if self.recent_hellos.iter().any(|(s, _)| *s == seq) {
            return Vec::new();
        }
        self.recent_hellos.push_back((seq, now));

        if let Some(slot) = self.sessions.assign(from, now, seq) {
            self.backend.create_pad(slot);
            let player_id = u16::try_from(slot).unwrap_or(u16::MAX);
            let welcome = Packet {
                player_id,
                value: welcome_caps(self.config.kbm_enabled),
                ..Packet::new(PacketKind::Welcome)
            };
            let resync = Packet {
                player_id,
                ..Packet::new(PacketKind::Resync)
            };
            vec![
                self.reply_encrypted(from, welcome),
                self.reply_encrypted(from, resync),
            ]
        } else {
            let reject = Packet {
                value: RejectReason::ServerFull as i32,
                ..Packet::new(PacketKind::Reject)
            };
            vec![self.reply_encrypted(from, reject)]
        }
    }

    fn on_bye(&mut self, seq: u64, from: SocketAddr) -> Vec<Reply> {
        let Some(slot) = self.sessions.slot_of(from) else {
            return Vec::new();
        };
        if !self.sessions.check_replay(slot, seq) {
            return Vec::new();
        }
        if let Some(slot) = self.sessions.release(from) {
            self.backend.neutralize_pad(slot);
            if self.config.kbm_enabled {
                self.backend.neutralize_kbm();
            }
            self.backend.destroy_pad(slot);
        }
        Vec::new()
    }

    fn on_heartbeat(
        &mut self,
        seq: u64,
        packet: Packet,
        from: SocketAddr,
        now: Instant,
    ) -> Vec<Reply> {
        let Some(slot) = self.sessions.slot_of(from) else {
            return Vec::new();
        };
        if !self.sessions.check_replay(slot, seq) {
            return Vec::new();
        }
        self.sessions.touch(from, now);
        let pong = Packet {
            value: packet.value,
            ..Packet::new(PacketKind::Pong)
        };
        vec![self.reply_encrypted(from, pong)]
    }

    fn on_input(&mut self, seq: u64, packet: Packet, from: SocketAddr, now: Instant) -> Vec<Reply> {
        let Some(slot) = self.sessions.slot_of(from) else {
            return Vec::new();
        };
        if !self.sessions.check_replay(slot, seq) {
            return Vec::new();
        }
        self.sessions.touch(from, now);

        let kbm = codes::is_kbm(packet.event_type);
        if kbm && !self.config.kbm_enabled {
            return Vec::new();
        }
        if !self
            .sessions
            .check_seq(slot, usize::from(kbm), packet.seq_id)
        {
            return Vec::new();
        }

        let target = if kbm {
            Target::KeyboardMouse
        } else {
            Target::Gamepad(slot)
        };
        self.backend.emit(
            target,
            InputEvent {
                event_type: codes::event_type(packet.event_type),
                code: packet.code,
                value: packet.value,
            },
        );
        Vec::new()
    }

    /// Drains pending rumble events across all active slots and builds `Rumble` replies.
    pub fn flush_rumble(&mut self) -> Vec<Reply> {
        let mut replies = Vec::new();
        for slot in 0..MAX_PLAYERS {
            let Some(addr) = self.sessions.addr_of(slot) else {
                continue;
            };
            for rumble in self.backend.poll_rumble(slot) {
                let player_id = u16::try_from(slot).unwrap_or(u16::MAX);
                let pkt = Packet::rumble(player_id, rumble.strong, rumble.weak, rumble.duration_ms);
                replies.push(self.reply_encrypted(addr, pkt));
            }
        }
        replies
    }

    /// Flushes rumble events and evicts any expired client sessions as of `now`.
    pub fn housekeep(&mut self, now: Instant) -> Vec<Reply> {
        let replies = self.flush_rumble();

        for slot in self.sessions.evict_expired(now, self.config.client_timeout) {
            self.backend.neutralize_pad(slot);
            if self.config.kbm_enabled {
                self.backend.neutralize_kbm();
            }
            self.backend.destroy_pad(slot);
        }

        replies
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{IpAddr, Ipv4Addr};
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_SEQ: AtomicU64 = AtomicU64::new(1);

    fn seal_test(pkt: Packet) -> [u8; ENCRYPTED_PACKET_SIZE] {
        let seq = TEST_SEQ.fetch_add(1, Ordering::Relaxed);
        seal_packet(&Config::default().server_key, DIR_C2S, seq, pkt)
    }

    #[derive(Debug, PartialEq, Eq)]
    enum Call {
        CreatePad(usize),
        DestroyPad(usize),
        NeutralizePad(usize),
        NeutralizeKbm,
        Emit(Target, InputEvent),
    }

    struct MockBackend {
        calls: Vec<Call>,
    }

    impl MockBackend {
        fn new() -> Self {
            Self { calls: Vec::new() }
        }
    }

    impl Backend for MockBackend {
        fn create_pad(&mut self, slot: usize) {
            self.calls.push(Call::CreatePad(slot));
        }
        fn destroy_pad(&mut self, slot: usize) {
            self.calls.push(Call::DestroyPad(slot));
        }
        fn neutralize_pad(&mut self, slot: usize) {
            self.calls.push(Call::NeutralizePad(slot));
        }
        fn neutralize_kbm(&mut self) {
            self.calls.push(Call::NeutralizeKbm);
        }
        fn emit(&mut self, target: Target, event: InputEvent) {
            self.calls.push(Call::Emit(target, event));
        }
        fn poll_rumble(&mut self, _slot: usize) -> Vec<Rumble> {
            Vec::new()
        }
    }

    fn addr(port: u16) -> SocketAddr {
        SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port)
    }

    fn hello() -> [u8; ENCRYPTED_PACKET_SIZE] {
        seal_test(Packet::new(PacketKind::Hello))
    }

    fn input(seq: u16, event_type: u16, code: u16, value: i32) -> [u8; ENCRYPTED_PACKET_SIZE] {
        seal_test(Packet::input(0, seq, event_type, code, value))
    }

    fn start() -> (ServerCore<MockBackend>, Instant) {
        let core = ServerCore::new(MockBackend::new(), Config::default());
        (core, Instant::now())
    }

    fn connect(core: &mut ServerCore<MockBackend>, from: SocketAddr, now: Instant) -> usize {
        let replies = core.handle_datagram(&hello(), from, now);
        let welcome = replies[0].packet;
        assert_eq!(welcome.kind(), Some(PacketKind::Welcome));
        welcome.player_id as usize
    }

    #[test]
    fn hello_assigns_first_slot_and_creates_pad() {
        let (mut core, now) = start();
        let slot = connect(&mut core, addr(1), now);
        assert_eq!(slot, 0);
        assert!(core.backend.calls.contains(&Call::CreatePad(0)));
    }

    #[test]
    fn hello_replies_with_resync_request() {
        let (mut core, now) = start();
        let replies = core.handle_datagram(&hello(), addr(1), now);
        let kinds: Vec<_> = replies.iter().map(|r| r.packet.kind()).collect();
        assert_eq!(
            kinds,
            vec![Some(PacketKind::Welcome), Some(PacketKind::Resync)]
        );
    }

    #[test]
    fn hello_fills_slots_then_rejects() {
        let (mut core, now) = start();
        for port in 1..=4 {
            connect(&mut core, addr(port), now);
        }
        let replies = core.handle_datagram(&hello(), addr(99), now);
        assert_eq!(replies.len(), 1);
        assert_eq!(replies[0].packet.kind(), Some(PacketKind::Reject));
        assert_eq!(replies[0].packet.value, RejectReason::ServerFull as i32);
    }

    #[test]
    fn input_from_unknown_addr_is_ignored() {
        let (mut core, now) = start();
        let replies =
            core.handle_datagram(&input(1, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        assert_eq!(replies, []);
        assert_eq!(core.backend.calls, []);
    }

    #[test]
    fn input_routes_to_connecting_slots_pad() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        core.handle_datagram(&input(1, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        assert_eq!(
            core.backend.calls,
            vec![Call::Emit(
                Target::Gamepad(0),
                InputEvent {
                    event_type: codes::EV_KEY,
                    code: codes::BTN_SOUTH,
                    value: 1
                }
            )]
        );
    }

    #[test]
    fn input_cannot_spoof_another_slot() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        connect(&mut core, addr(2), now);
        core.backend.calls.clear();
        let spoof = Packet::input(0, 1, codes::EV_KEY, codes::BTN_SOUTH, 1);
        core.handle_datagram(&seal_test(spoof), addr(2), now);
        assert_eq!(
            core.backend.calls,
            vec![Call::Emit(
                Target::Gamepad(1),
                InputEvent {
                    event_type: codes::EV_KEY,
                    code: codes::BTN_SOUTH,
                    value: 1
                }
            )]
        );
    }

    #[test]
    fn duplicate_and_out_of_order_input_dropped() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        core.handle_datagram(&input(5, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        core.handle_datagram(&input(5, codes::EV_KEY, codes::BTN_SOUTH, 0), addr(1), now);
        core.handle_datagram(&input(3, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        assert_eq!(core.backend.calls.len(), 1);
    }

    #[test]
    fn kbm_and_gamepad_routes_have_independent_sequences() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        let kbm = codes::EV_KEY | codes::ROUTE_KBM;
        core.handle_datagram(&input(5, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        core.handle_datagram(&input(5, kbm, codes::BTN_LEFT, 1), addr(1), now);
        assert_eq!(core.backend.calls.len(), 2);
        assert_eq!(
            core.backend.calls[1],
            Call::Emit(
                Target::KeyboardMouse,
                InputEvent {
                    event_type: codes::EV_KEY,
                    code: codes::BTN_LEFT,
                    value: 1
                }
            )
        );
    }

    #[test]
    fn heartbeat_replies_with_pong_echoing_timestamp() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        let mut hb = Packet::new(PacketKind::Heartbeat);
        hb.value = 12345;
        let replies = core.handle_datagram(&seal_test(hb), addr(1), now);
        assert_eq!(replies.len(), 1);
        assert_eq!(replies[0].packet.kind(), Some(PacketKind::Pong));
        assert_eq!(replies[0].packet.value, 12345);
    }

    #[test]
    fn heartbeat_from_unknown_addr_is_ignored() {
        let (mut core, now) = start();
        let hb = Packet::new(PacketKind::Heartbeat);
        assert_eq!(core.handle_datagram(&seal_test(hb), addr(1), now), []);
    }

    #[test]
    fn reconnect_resets_sequence() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.handle_datagram(&input(10, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        core.handle_datagram(&input(1, codes::EV_KEY, codes::BTN_SOUTH, 1), addr(1), now);
        assert_eq!(core.backend.calls.len(), 1);
    }

    #[test]
    fn bye_neutralizes_and_destroys_pad() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        let bye = Packet::new(PacketKind::Bye);
        core.handle_datagram(&seal_test(bye), addr(1), now);
        assert!(core.backend.calls.contains(&Call::NeutralizePad(0)));
        assert!(core.backend.calls.contains(&Call::DestroyPad(0)));
    }

    #[test]
    fn stale_client_is_evicted_and_slot_reusable() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        let later = now + core.client_timeout() + Duration::from_millis(1);
        let replies = core.housekeep(later);
        assert_eq!(replies, []);
        assert!(core.backend.calls.contains(&Call::NeutralizePad(0)));
        assert!(core.backend.calls.contains(&Call::DestroyPad(0)));
        assert_eq!(connect(&mut core, addr(2), later), 0);
    }

    #[test]
    fn active_client_is_not_evicted() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        let hb = Packet::new(PacketKind::Heartbeat);
        let step = Duration::from_millis(100);
        for i in 1..=60u32 {
            let t = now + step * i;
            core.handle_datagram(&seal_test(hb), addr(1), t);
            core.backend.calls.clear();
            core.housekeep(t);
            assert!(
                !core.backend.calls.contains(&Call::DestroyPad(0)),
                "evicted at step {i}"
            );
        }
    }

    #[test]
    fn malformed_datagram_is_ignored() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        assert_eq!(core.handle_datagram(b"not a packet", addr(1), now), []);
        assert_eq!(core.backend.calls, []);
    }

    #[test]
    fn wrong_version_datagram_is_ignored() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        let mut p = Packet::new(PacketKind::Hello);
        p.version = fraypad_protocol::PROTOCOL_VERSION + 1;
        assert_eq!(core.handle_datagram(&seal_test(p), addr(1), now), []);
    }

    #[test]
    fn discover_returns_announce_with_slots_port_and_name() {
        let config = Config {
            listen_port: 54321,
            ..Config::default()
        };
        let mut core = ServerCore::new(MockBackend::new(), config);
        core.set_server_name("desk-linux");
        let now = Instant::now();
        connect(&mut core, addr(1), now);

        let replies =
            core.handle_datagram(&Packet::new(PacketKind::Discover).to_bytes(), addr(99), now);
        assert_eq!(replies.len(), 1);
        assert_eq!(replies[0].to, addr(99));

        assert_eq!(
            fraypad_protocol::decode_announce(replies[0].as_bytes()),
            Some((
                1,
                54321,
                server_fingerprint(&config.server_key),
                "desk-linux"
            ))
        );
    }

    #[test]
    fn kbm_disabled_sets_welcome_cap_and_drops_kbm_events() {
        let config = Config {
            kbm_enabled: false,
            ..Config::default()
        };
        let mut core = ServerCore::new(MockBackend::new(), config);
        let now = Instant::now();

        let replies = core.handle_datagram(&hello(), addr(1), now);
        assert_eq!(replies[0].packet.kind(), Some(PacketKind::Welcome));
        assert!(!fraypad_protocol::welcome_supports_kbm(
            replies[0].packet.value
        ));

        core.backend.calls.clear();
        let kbm_pkt = Packet::input(0, 1, codes::EV_KEY | codes::ROUTE_KBM, codes::KEY_A, 1);
        core.handle_datagram(&seal_test(kbm_pkt), addr(1), now);
        assert_eq!(core.backend.calls, []);
    }

    #[test]
    fn bye_neutralizes_kbm_when_enabled() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();
        core.handle_datagram(&seal_test(Packet::new(PacketKind::Bye)), addr(1), now);
        assert!(core.backend.calls.contains(&Call::NeutralizeKbm));
    }

    #[test]
    fn plaintext_and_replayed_packets_are_dropped() {
        let (mut core, now) = start();
        connect(&mut core, addr(1), now);
        core.backend.calls.clear();

        let plain = Packet::input(0, 1, codes::EV_KEY, codes::BTN_SOUTH, 1).to_bytes();
        assert_eq!(core.handle_datagram(&plain, addr(1), now), []);
        assert_eq!(core.backend.calls, []);

        let sealed = input(1, codes::EV_KEY, codes::BTN_SOUTH, 1);
        core.handle_datagram(&sealed, addr(1), now);
        assert_eq!(core.backend.calls.len(), 1);
        // Replay exact same datagram -> dropped
        core.handle_datagram(&sealed, addr(1), now);
        assert_eq!(core.backend.calls.len(), 1);
    }

    #[test]
    fn discover_disabled_returns_no_reply() {
        let config = Config {
            discover_enabled: false,
            ..Config::default()
        };
        let mut core = ServerCore::new(MockBackend::new(), config);
        let replies = core.handle_datagram(
            &Packet::new(PacketKind::Discover).to_bytes(),
            addr(99),
            Instant::now(),
        );
        assert_eq!(replies, []);
    }

    #[test]
    fn pair_req_is_rate_limited_and_capped() {
        let mut core =
            ServerCore::new(MockBackend::new(), Config::default()).with_pairing_pin("123456");
        let mut now = Instant::now();
        let req = fraypad_protocol::encode_pair_req(&[0x55u8; 32]);
        for i in 0..5 {
            let replies = core.handle_datagram(&req, addr(10 + i), now);
            assert_eq!(replies.len(), 1);
            assert_eq!(replies[0].packet.kind(), Some(PacketKind::PairResp));
        }
        // 6th attempt within 60s is dropped
        assert_eq!(core.handle_datagram(&req, addr(20), now), []);

        // Advance past 60s windows until total run cap (20) is reached
        for _ in 0..3 {
            now += Duration::from_secs(61);
            for i in 0..5 {
                let replies = core.handle_datagram(&req, addr(30 + i), now);
                assert_eq!(replies.len(), 1);
            }
        }
        now += Duration::from_secs(61);
        assert_eq!(core.handle_datagram(&req, addr(99), now), []);
    }
}
