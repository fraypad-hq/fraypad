//! Wire-format definitions, AEAD framing, replay protection, and Linux `evdev` constants for Fraypad.
//!
//! Control messages use a fixed 16-byte little-endian [`Packet`] wrapped in a
//! 40-byte `ChaCha20-Poly1305` AEAD datagram via [`seal_packet`] and [`open_packet`].
//! `Announce` appends an 8-byte server identity fingerprint and up to 48 UTF-8 bytes
//! of server name, and `PairReq`/`PairResp` carry X25519 PIN-authenticated pairing.
//!
//! # Example
//!
//! ```
//! use fraypad_protocol::{Packet, PacketKind, codes};
//!
//! let pkt = Packet::input(0, 1, codes::EV_KEY, codes::BTN_SOUTH, 1);
//! let bytes = pkt.to_bytes();
//! let decoded = Packet::from_bytes(&bytes).expect("valid packet");
//! assert_eq!(decoded.kind(), Some(PacketKind::Input));
//! ```

use bytemuck::{Pod, Zeroable};
use chacha20poly1305::{ChaCha20Poly1305, KeyInit, Nonce, Tag, aead::AeadInPlace};
use sha2::{Digest, Sha256};

/// Magic header (`0xF3A9`) identifying Fraypad protocol packets.
pub const PACKET_MAGIC: u16 = 0xF3A9;

/// Current wire protocol version.
pub const PROTOCOL_VERSION: u8 = 1;

/// Fixed byte size of a serialized [`Packet`].
pub const PACKET_SIZE: usize = 16;

/// Byte length of the server identity fingerprint in [`PacketKind::Announce`].
pub const SERVER_ID_LEN: usize = 8;

/// Maximum UTF-8 byte length of the optional server name suffix in an
/// [`PacketKind::Announce`] datagram.
pub const MAX_ANNOUNCE_NAME_LEN: usize = 48;

/// Maximum serialized byte size of a [`PacketKind::Announce`] datagram.
pub const MAX_ANNOUNCE_SIZE: usize = PACKET_SIZE + SERVER_ID_LEN + MAX_ANNOUNCE_NAME_LEN;

/// Direction byte for client-to-server AEAD nonces.
pub const DIR_C2S: u8 = 1;

/// Direction byte for server-to-client AEAD nonces.
pub const DIR_S2C: u8 = 2;

/// Byte size of an AEAD-wrapped [`Packet`]: `seq (8B) | ciphertext (16B) | tag (16B)`.
pub const ENCRYPTED_PACKET_SIZE: usize = 8 + PACKET_SIZE + 16;

/// Byte size of a [`PacketKind::PairReq`] datagram: `header (16B) | client_pk (32B)`.
pub const PAIR_REQ_SIZE: usize = PACKET_SIZE + 32;

/// Byte size of a [`PacketKind::PairResp`] datagram:
/// `header (16B) | server_pk (32B) | ciphertext (32B) | tag (16B)`.
pub const PAIR_RESP_SIZE: usize = PACKET_SIZE + 32 + 32 + 16;

/// A fixed-size 16-byte Fraypad UDP datagram.
#[repr(C)]
#[derive(Debug, Copy, Clone, PartialEq, Eq, Pod, Zeroable)]
pub struct Packet {
    /// Magic header; must equal [`PACKET_MAGIC`].
    pub magic: u16,
    /// Protocol version; must equal [`PROTOCOL_VERSION`].
    pub version: u8,
    /// Discriminant for [`PacketKind`].
    pub kind: u8,
    /// Assigned player slot (`0..=3`) for gamepad routing.
    pub player_id: u16,
    /// Per-route wrapping sequence number (`Input` packets only).
    pub seq_id: u16,
    /// `evdev` event type (bit 15 = [`codes::ROUTE_KBM`]), or weak rumble magnitude.
    pub event_type: u16,
    /// `evdev` event code, or strong rumble magnitude.
    pub code: u16,
    /// `evdev` event value, timestamp payload, reject reason, or rumble duration (ms).
    pub value: i32,
}

/// Discriminant identifying the purpose of a [`Packet`].
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
#[repr(u8)]
pub enum PacketKind {
    /// Client-to-server connection request.
    Hello = 0,
    /// Server-to-client connection acceptance carrying assigned `player_id`.
    Welcome = 1,
    /// Server-to-client connection rejection carrying a [`RejectReason`].
    Reject = 2,
    /// Client-to-server graceful disconnect notification.
    Bye = 3,
    /// Client-to-server controller, keyboard, or mouse input event.
    Input = 4,
    /// Client-to-server keepalive and RTT probe.
    Heartbeat = 5,
    /// Server-to-client heartbeat reply echoing the probe timestamp.
    Pong = 6,
    /// Server-to-client force-feedback rumble command.
    Rumble = 7,
    /// Server-to-client request to re-send full cached input state.
    Resync = 8,
    /// Client-to-server LAN broadcast discovery probe.
    Discover = 9,
    /// Server-to-client unicast discovery reply carrying slots, port, and optional name.
    Announce = 10,
    /// Client-to-server pairing request carrying an ephemeral X25519 public key.
    PairReq = 11,
    /// Server-to-client pairing response carrying server X25519 public key and wrapped secret.
    PairResp = 12,
}

impl PacketKind {
    /// Converts a raw wire byte into a [`PacketKind`], returning `None` if unknown.
    #[must_use]
    pub const fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Hello),
            1 => Some(Self::Welcome),
            2 => Some(Self::Reject),
            3 => Some(Self::Bye),
            4 => Some(Self::Input),
            5 => Some(Self::Heartbeat),
            6 => Some(Self::Pong),
            7 => Some(Self::Rumble),
            8 => Some(Self::Resync),
            9 => Some(Self::Discover),
            10 => Some(Self::Announce),
            11 => Some(Self::PairReq),
            12 => Some(Self::PairResp),
            _ => None,
        }
    }
}

/// Reason code carried in [`PacketKind::Reject`] packets.
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
#[repr(i32)]
pub enum RejectReason {
    /// All player slots are currently occupied.
    ServerFull = 0,
    /// Client protocol version does not match [`PROTOCOL_VERSION`].
    VersionMismatch = 1,
}

/// Capability bit in [`PacketKind::Welcome`] `value` indicating capability flags are present.
pub const CAP_FLAGS_PRESENT: i32 = i32::MIN;

/// Capability bit in [`PacketKind::Welcome`] `value` indicating keyboard/mouse routing is enabled.
pub const CAP_KBM: i32 = 1 << 0;

/// Encodes server capability flags for [`PacketKind::Welcome`]'s `value` field.
#[must_use]
pub const fn welcome_caps(kbm_enabled: bool) -> i32 {
    if kbm_enabled {
        CAP_FLAGS_PRESENT | CAP_KBM
    } else {
        CAP_FLAGS_PRESENT
    }
}

/// Returns whether a [`PacketKind::Welcome`] `value` advertises keyboard/mouse support.
///
/// Legacy servers send `0` (without [`CAP_FLAGS_PRESENT`]), which defaults to `true`.
#[must_use]
pub const fn welcome_supports_kbm(value: i32) -> bool {
    if value & CAP_FLAGS_PRESENT == 0 {
        true
    } else {
        value & CAP_KBM != 0
    }
}

/// Linux `evdev` event type, button, axis, and key constants used on the wire.
#[allow(missing_docs)]
pub mod codes {
    pub const ROUTE_KBM: u16 = 1 << 15;

    pub const TYPE_MASK: u16 = 0x7FFF;

    pub const EV_SYN: u16 = 0;
    pub const EV_KEY: u16 = 1;
    pub const EV_REL: u16 = 2;
    pub const EV_ABS: u16 = 3;

    /// Extracts the underlying `evdev` event type without the [`ROUTE_KBM`] bit.
    #[must_use]
    pub const fn event_type(event_type: u16) -> u16 {
        event_type & TYPE_MASK
    }

    /// Returns `true` if `event_type` is routed to the keyboard/mouse device.
    #[must_use]
    pub const fn is_kbm(event_type: u16) -> bool {
        event_type & ROUTE_KBM != 0
    }

    pub const BTN_SOUTH: u16 = 0x130;
    pub const BTN_EAST: u16 = 0x131;
    pub const BTN_NORTH: u16 = 0x133;
    pub const BTN_WEST: u16 = 0x134;
    pub const BTN_TL: u16 = 0x136;
    pub const BTN_TR: u16 = 0x137;
    pub const BTN_TL2: u16 = 0x138;
    pub const BTN_TR2: u16 = 0x139;
    pub const BTN_SELECT: u16 = 0x13A;
    pub const BTN_START: u16 = 0x13B;
    pub const BTN_MODE: u16 = 0x13C;
    pub const BTN_THUMBL: u16 = 0x13D;
    pub const BTN_THUMBR: u16 = 0x13E;

    pub const ABS_X: u16 = 0;
    pub const ABS_Y: u16 = 1;
    pub const ABS_Z: u16 = 2;
    pub const ABS_RX: u16 = 3;
    pub const ABS_RY: u16 = 4;
    pub const ABS_RZ: u16 = 5;
    pub const ABS_HAT0X: u16 = 16;
    pub const ABS_HAT0Y: u16 = 17;

    pub const REL_X: u16 = 0;
    pub const REL_Y: u16 = 1;
    pub const REL_HWHEEL: u16 = 6;
    pub const REL_WHEEL: u16 = 8;

    pub const BTN_LEFT: u16 = 0x110;
    pub const BTN_RIGHT: u16 = 0x111;
    pub const BTN_MIDDLE: u16 = 0x112;

    pub const KEY_A: u16 = 30;
    pub const KEY_Z: u16 = 44;
    pub const KEY_1: u16 = 2;
    pub const KEY_0: u16 = 11;
    pub const KEY_ESC: u16 = 1;
    pub const KEY_TAB: u16 = 15;
    pub const KEY_CAPSLOCK: u16 = 58;
    pub const KEY_ENTER: u16 = 28;
    pub const KEY_BACKSPACE: u16 = 14;
    pub const KEY_SPACE: u16 = 57;
    pub const KEY_MINUS: u16 = 12;
    pub const KEY_EQUAL: u16 = 13;
    pub const KEY_LEFTBRACE: u16 = 26;
    pub const KEY_RIGHTBRACE: u16 = 27;
    pub const KEY_BACKSLASH: u16 = 43;
    pub const KEY_SEMICOLON: u16 = 39;
    pub const KEY_APOSTROPHE: u16 = 40;
    pub const KEY_GRAVE: u16 = 41;
    pub const KEY_COMMA: u16 = 51;
    pub const KEY_DOT: u16 = 52;
    pub const KEY_SLASH: u16 = 53;
    pub const KEY_LEFTSHIFT: u16 = 42;
    pub const KEY_RIGHTSHIFT: u16 = 54;
    pub const KEY_LEFTCTRL: u16 = 29;
    pub const KEY_LEFTALT: u16 = 56;
    pub const KEY_LEFTMETA: u16 = 125;
    pub const KEY_UP: u16 = 103;
    pub const KEY_DOWN: u16 = 108;
    pub const KEY_LEFT: u16 = 105;
    pub const KEY_RIGHT: u16 = 106;
    pub const KEY_DELETE: u16 = 111;
    pub const KEY_HOME: u16 = 102;
    pub const KEY_END: u16 = 107;
    pub const KEY_PAGEUP: u16 = 104;
    pub const KEY_PAGEDOWN: u16 = 109;
}

impl Packet {
    /// Creates a new packet of the given `kind` with zeroed payload fields.
    #[must_use]
    pub const fn new(kind: PacketKind) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PROTOCOL_VERSION,
            kind: kind as u8,
            player_id: 0,
            seq_id: 0,
            event_type: 0,
            code: 0,
            value: 0,
        }
    }

    /// Decodes the packet's [`PacketKind`], or returns `None` if unknown.
    #[must_use]
    pub const fn kind(self) -> Option<PacketKind> {
        PacketKind::from_u8(self.kind)
    }

    /// Returns `true` if the packet carries the expected magic and protocol version.
    #[must_use]
    pub const fn is_valid(&self) -> bool {
        self.magic == PACKET_MAGIC && self.version == PROTOCOL_VERSION
    }

    /// Constructs an [`PacketKind::Input`] packet.
    #[must_use]
    pub const fn input(
        player_id: u16,
        seq_id: u16,
        event_type: u16,
        code: u16,
        value: i32,
    ) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PROTOCOL_VERSION,
            kind: PacketKind::Input as u8,
            player_id,
            seq_id,
            event_type,
            code,
            value,
        }
    }

    /// Constructs a [`PacketKind::Rumble`] packet with strong/weak magnitudes and duration.
    #[must_use]
    pub fn rumble(player_id: u16, strong: u16, weak: u16, duration_ms: u32) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PROTOCOL_VERSION,
            kind: PacketKind::Rumble as u8,
            player_id,
            seq_id: 0,
            event_type: weak,
            code: strong,
            value: duration_ms.min(i32::MAX as u32).cast_signed(),
        }
    }

    /// Extracts `(strong, weak, duration_ms)` if this is a [`PacketKind::Rumble`] packet.
    #[must_use]
    pub fn rumble_params(self) -> Option<(u16, u16, u32)> {
        if self.kind() == Some(PacketKind::Rumble) {
            Some((
                self.code,
                self.event_type,
                self.value.max(0).cast_unsigned(),
            ))
        } else {
            None
        }
    }

    /// Serializes the packet into its 16-byte little-endian wire representation.
    #[must_use]
    pub fn to_bytes(self) -> [u8; PACKET_SIZE] {
        bytemuck::cast(self)
    }

    /// Parses and validates a packet from raw datagram bytes.
    #[must_use]
    pub fn from_bytes(bytes: &[u8]) -> Option<Self> {
        let arr: [u8; PACKET_SIZE] = bytes.try_into().ok()?;
        let packet: Self = bytemuck::cast(arr);
        if packet.is_valid() {
            Some(packet)
        } else {
            None
        }
    }

    /// Constructs a [`PacketKind::Announce`] header packet.
    #[must_use]
    pub const fn announce(active_slots: u16, port: u16) -> Self {
        Self {
            magic: PACKET_MAGIC,
            version: PROTOCOL_VERSION,
            kind: PacketKind::Announce as u8,
            player_id: active_slots,
            seq_id: 0,
            event_type: 0,
            code: 0,
            value: port as i32,
        }
    }
}

/// Truncates `s` to at most `max_bytes` while staying on a valid UTF-8 boundary.
#[must_use]
pub fn truncate_utf8(s: &str, max_bytes: usize) -> &str {
    if s.len() <= max_bytes {
        return s;
    }
    let mut end = max_bytes;
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    &s[..end]
}

/// Computes the 8-byte server identity fingerprint from a 32-byte server key.
#[must_use]
pub fn server_fingerprint(key: &[u8; 32]) -> [u8; SERVER_ID_LEN] {
    let hash = Sha256::digest(key);
    let mut id = [0u8; SERVER_ID_LEN];
    id.copy_from_slice(&hash[..SERVER_ID_LEN]);
    id
}

const fn aead_nonce(dir: u8, seq: u64) -> [u8; 12] {
    let seq_le = seq.to_le_bytes();
    [
        dir, 0, 0, 0, seq_le[0], seq_le[1], seq_le[2], seq_le[3], seq_le[4], seq_le[5], seq_le[6],
        seq_le[7],
    ]
}

/// Encrypts and authenticates a [`Packet`] using `ChaCha20-Poly1305`.
#[must_use]
pub fn seal_packet(
    key: &[u8; 32],
    dir: u8,
    seq: u64,
    packet: Packet,
) -> [u8; ENCRYPTED_PACKET_SIZE] {
    let seq_bytes = seq.to_le_bytes();
    let nonce_bytes = aead_nonce(dir, seq);
    let mut buf = packet.to_bytes();
    let cipher = ChaCha20Poly1305::new(key.into());
    let tag = cipher
        .encrypt_in_place_detached(Nonce::from_slice(&nonce_bytes), &seq_bytes, &mut buf)
        .expect("ChaCha20-Poly1305 encryption of fixed 16-byte packet never fails");

    let mut out = [0u8; ENCRYPTED_PACKET_SIZE];
    out[..8].copy_from_slice(&seq_bytes);
    out[8..8 + PACKET_SIZE].copy_from_slice(&buf);
    out[8 + PACKET_SIZE..].copy_from_slice(tag.as_slice());
    out
}

/// Decrypts and verifies an AEAD-wrapped [`Packet`], returning `(seq, packet)` on success.
#[must_use]
pub fn open_packet(key: &[u8; 32], dir: u8, bytes: &[u8]) -> Option<(u64, Packet)> {
    if bytes.len() != ENCRYPTED_PACKET_SIZE {
        return None;
    }
    let seq_bytes: [u8; 8] = bytes[..8].try_into().ok()?;
    let seq = u64::from_le_bytes(seq_bytes);
    if seq == 0 {
        return None;
    }
    let nonce_bytes = aead_nonce(dir, seq);
    let mut buf: [u8; PACKET_SIZE] = bytes[8..8 + PACKET_SIZE].try_into().ok()?;
    let tag = Tag::from_slice(&bytes[8 + PACKET_SIZE..]);
    let cipher = ChaCha20Poly1305::new(key.into());
    cipher
        .decrypt_in_place_detached(Nonce::from_slice(&nonce_bytes), &seq_bytes, &mut buf, tag)
        .ok()?;
    let packet = Packet::from_bytes(&buf)?;
    Some((seq, packet))
}

/// 64-packet sliding-window replay filter for `u64` sequence numbers.
#[derive(Debug, Copy, Clone, Default)]
pub struct ReplayWindow {
    max_seq: u64,
    bitmap: u64,
}

impl ReplayWindow {
    /// Creates an empty replay window starting at sequence `0`.
    #[must_use]
    pub const fn new() -> Self {
        Self {
            max_seq: 0,
            bitmap: 0,
        }
    }

    /// Returns `true` and records `seq` if it is non-zero, unseen, and within the 64-packet window.
    pub const fn check_and_accept(&mut self, seq: u64) -> bool {
        if seq == 0 {
            return false;
        }
        if seq > self.max_seq {
            let shift = seq - self.max_seq;
            self.bitmap = if shift >= 64 { 0 } else { self.bitmap << shift };
            self.bitmap |= 1;
            self.max_seq = seq;
            return true;
        }
        let diff = self.max_seq - seq;
        if diff >= 64 {
            return false;
        }
        let mask = 1u64 << diff;
        if self.bitmap & mask != 0 {
            return false;
        }
        self.bitmap |= mask;
        true
    }
}

/// Derives the 32-byte key used to wrap the server key during PIN-authenticated pairing.
#[must_use]
pub fn derive_pair_wrap_key(shared_secret: &[u8; 32], pin: &str) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(b"fraypad-pair-v1:");
    hasher.update(shared_secret);
    hasher.update(pin.as_bytes());
    hasher.finalize().into()
}

/// Encodes a [`PacketKind::PairReq`] datagram carrying an X25519 public key.
#[must_use]
pub fn encode_pair_req(client_pk: &[u8; 32]) -> [u8; PAIR_REQ_SIZE] {
    let mut out = [0u8; PAIR_REQ_SIZE];
    out[..PACKET_SIZE].copy_from_slice(&Packet::new(PacketKind::PairReq).to_bytes());
    out[PACKET_SIZE..].copy_from_slice(client_pk);
    out
}

/// Decodes a [`PacketKind::PairReq`] datagram into the client's X25519 public key.
#[must_use]
pub fn decode_pair_req(bytes: &[u8]) -> Option<[u8; 32]> {
    if bytes.len() != PAIR_REQ_SIZE {
        return None;
    }
    let header = Packet::from_bytes(&bytes[..PACKET_SIZE])?;
    if header.kind() != Some(PacketKind::PairReq) {
        return None;
    }
    bytes[PACKET_SIZE..].try_into().ok()
}

/// Encrypts `server_key` into a [`PacketKind::PairResp`] datagram using `shared_secret` and `pin`.
#[must_use]
pub fn seal_pair_resp(
    shared_secret: &[u8; 32],
    pin: &str,
    server_pk: &[u8; 32],
    server_key: &[u8; 32],
) -> [u8; PAIR_RESP_SIZE] {
    let wrap_key = derive_pair_wrap_key(shared_secret, pin);
    let mut buf = *server_key;
    let nonce = [0u8; 12];
    let cipher = ChaCha20Poly1305::new((&wrap_key).into());
    let tag = cipher
        .encrypt_in_place_detached(Nonce::from_slice(&nonce), server_pk, &mut buf)
        .expect("ChaCha20-Poly1305 encryption of 32-byte key never fails");

    let mut out = [0u8; PAIR_RESP_SIZE];
    out[..PACKET_SIZE].copy_from_slice(&Packet::new(PacketKind::PairResp).to_bytes());
    out[PACKET_SIZE..PACKET_SIZE + 32].copy_from_slice(server_pk);
    out[PACKET_SIZE + 32..PACKET_SIZE + 64].copy_from_slice(&buf);
    out[PACKET_SIZE + 64..].copy_from_slice(tag.as_slice());
    out
}

/// Decrypts a [`PacketKind::PairResp`] datagram using `shared_secret` and `pin`.
#[must_use]
pub fn open_pair_resp_with_secret(
    shared_secret: &[u8; 32],
    pin: &str,
    bytes: &[u8],
) -> Option<[u8; 32]> {
    if bytes.len() != PAIR_RESP_SIZE {
        return None;
    }
    let header = Packet::from_bytes(&bytes[..PACKET_SIZE])?;
    if header.kind() != Some(PacketKind::PairResp) {
        return None;
    }
    let server_pk = &bytes[PACKET_SIZE..PACKET_SIZE + 32];
    let mut buf: [u8; 32] = bytes[PACKET_SIZE + 32..PACKET_SIZE + 64].try_into().ok()?;
    let tag = Tag::from_slice(&bytes[PACKET_SIZE + 64..]);
    let wrap_key = derive_pair_wrap_key(shared_secret, pin);
    let nonce = [0u8; 12];
    let cipher = ChaCha20Poly1305::new((&wrap_key).into());
    cipher
        .decrypt_in_place_detached(Nonce::from_slice(&nonce), server_pk, &mut buf, tag)
        .ok()?;
    Some(buf)
}

/// Encodes a [`PacketKind::Announce`] datagram (`16B` header + `8B` `server_id` + up to
/// [`MAX_ANNOUNCE_NAME_LEN`] UTF-8 bytes of `server_name`).
#[must_use]
pub fn encode_announce(
    active_slots: u16,
    port: u16,
    server_id: [u8; SERVER_ID_LEN],
    server_name: &str,
) -> Vec<u8> {
    let header = Packet::announce(active_slots, port).to_bytes();
    let name_bytes = truncate_utf8(server_name, MAX_ANNOUNCE_NAME_LEN).as_bytes();
    let mut out = Vec::with_capacity(PACKET_SIZE + SERVER_ID_LEN + name_bytes.len());
    out.extend_from_slice(&header);
    out.extend_from_slice(&server_id);
    out.extend_from_slice(name_bytes);
    out
}

/// Decodes a [`PacketKind::Announce`] datagram into `(active_slots, port, server_id, server_name)`.
#[must_use]
pub fn decode_announce(bytes: &[u8]) -> Option<(u16, u16, [u8; SERVER_ID_LEN], &str)> {
    if bytes.len() < PACKET_SIZE + SERVER_ID_LEN || bytes.len() > MAX_ANNOUNCE_SIZE {
        return None;
    }
    let packet = Packet::from_bytes(&bytes[..PACKET_SIZE])?;
    if packet.kind() != Some(PacketKind::Announce) {
        return None;
    }
    let port = u16::try_from(packet.value).ok()?;
    let server_id: [u8; SERVER_ID_LEN] = bytes[PACKET_SIZE..PACKET_SIZE + SERVER_ID_LEN]
        .try_into()
        .ok()?;
    let name = core::str::from_utf8(&bytes[PACKET_SIZE + SERVER_ID_LEN..]).ok()?;
    Some((packet.player_id, port, server_id, name))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packet_is_sixteen_bytes() {
        assert_eq!(core::mem::size_of::<Packet>(), PACKET_SIZE);
    }

    #[test]
    fn packet_round_trips_through_bytes() {
        let p = Packet::input(2, 7, codes::EV_ABS, codes::ABS_X, -1234);
        let bytes = p.to_bytes();
        assert_eq!(bytes.len(), PACKET_SIZE);
        assert_eq!(Packet::from_bytes(&bytes), Some(p));
    }

    #[test]
    fn bad_magic_is_rejected() {
        let mut p = Packet::input(0, 1, codes::EV_KEY, codes::BTN_SOUTH, 1);
        p.magic = 0xDEAD;
        assert_eq!(Packet::from_bytes(&p.to_bytes()), None);
    }

    #[test]
    fn wrong_version_is_rejected() {
        let mut p = Packet::new(PacketKind::Hello);
        p.version = PROTOCOL_VERSION + 1;
        assert!(!p.is_valid());
        assert_eq!(Packet::from_bytes(&p.to_bytes()), None);
    }

    #[test]
    fn truncated_bytes_are_rejected() {
        let p = Packet::new(PacketKind::Hello).to_bytes();
        assert_eq!(Packet::from_bytes(&p[..15]), None);
        assert_eq!(Packet::from_bytes(&[]), None);
    }

    #[test]
    fn kind_discriminants_round_trip() {
        for kind in [
            PacketKind::Hello,
            PacketKind::Welcome,
            PacketKind::Reject,
            PacketKind::Bye,
            PacketKind::Input,
            PacketKind::Heartbeat,
            PacketKind::Pong,
            PacketKind::Rumble,
            PacketKind::Resync,
            PacketKind::Discover,
            PacketKind::Announce,
        ] {
            assert_eq!(PacketKind::from_u8(kind as u8), Some(kind));
        }
        assert_eq!(PacketKind::from_u8(200), None);
    }

    #[test]
    fn input_preserves_route_bit() {
        let kbm = Packet::input(1, 1, codes::EV_KEY | codes::ROUTE_KBM, codes::BTN_LEFT, 1);
        assert!(codes::is_kbm(kbm.event_type));
        assert_eq!(codes::event_type(kbm.event_type), codes::EV_KEY);

        let pad = Packet::input(1, 2, codes::EV_ABS, codes::ABS_Y, 5);
        assert!(!codes::is_kbm(pad.event_type));
        assert_eq!(codes::event_type(pad.event_type), codes::EV_ABS);
    }

    #[test]
    fn keyboard_codes_match_the_evdev_uapi() {
        assert_eq!(codes::KEY_A, 30);
        assert_eq!(codes::KEY_Z, 44);
        assert_eq!(codes::KEY_1, 2);
        assert_eq!(codes::KEY_0, 11);
        assert_eq!(codes::KEY_ENTER, 28);
        assert_eq!(codes::KEY_BACKSPACE, 14);
        assert_eq!(codes::KEY_SPACE, 57);
        assert_eq!(codes::KEY_LEFTSHIFT, 42);
        assert_eq!(codes::KEY_LEFTCTRL, 29);
        assert_eq!(codes::KEY_ESC, 1);
        assert_eq!(codes::KEY_UP, 103);
        assert_eq!(codes::KEY_LEFT, 105);
    }

    #[test]
    fn rumble_params_survive_round_trip() {
        let p = Packet::rumble(3, 40000, 20000, 250);
        let decoded = Packet::from_bytes(&p.to_bytes()).expect("valid");
        assert_eq!(decoded.rumble_params(), Some((40000, 20000, 250)));
    }

    #[test]
    fn input_equality_supports_state_snapshot_diffing() {
        let a = Packet::input(0, 5, codes::EV_ABS, codes::ABS_X, 100);
        let b = Packet::input(0, 9, codes::EV_ABS, codes::ABS_X, 100);
        assert_ne!(a, b);
        assert_eq!(a.code, b.code);
    }

    #[test]
    fn announce_round_trips_and_truncates_utf8() {
        let server_id = [1, 2, 3, 4, 5, 6, 7, 8];
        let bytes = encode_announce(2, 54321, server_id, "living-room-pc");
        assert_eq!(
            bytes.len(),
            PACKET_SIZE + SERVER_ID_LEN + "living-room-pc".len()
        );
        assert_eq!(
            decode_announce(&bytes),
            Some((2, 54321, server_id, "living-room-pc"))
        );

        let long_name = "🦀".repeat(20); // 80 UTF-8 bytes -> max 12 emojis (48 bytes)
        let truncated = encode_announce(1, 50000, server_id, &long_name);
        assert_eq!(truncated.len(), MAX_ANNOUNCE_SIZE);
        let (slots, port, decoded_id, decoded_name) =
            decode_announce(&truncated).expect("valid announce");
        assert_eq!(slots, 1);
        assert_eq!(port, 50000);
        assert_eq!(decoded_id, server_id);
        assert_eq!(decoded_name.chars().count(), 12);
    }

    #[test]
    fn aead_seal_and_open_round_trip_and_reject_tamper() {
        let key = [0x42u8; 32];
        let pkt = Packet::input(0, 3, codes::EV_KEY, codes::BTN_SOUTH, 1);
        let mut sealed = seal_packet(&key, DIR_C2S, 1, pkt);
        assert_eq!(open_packet(&key, DIR_C2S, &sealed), Some((1, pkt)));
        assert_eq!(open_packet(&key, DIR_S2C, &sealed), None);

        sealed[20] ^= 0xFF;
        assert_eq!(open_packet(&key, DIR_C2S, &sealed), None);
    }

    #[test]
    fn replay_window_handles_out_of_order_and_blocks_replays() {
        let mut win = ReplayWindow::new();
        assert!(!win.check_and_accept(0));
        assert!(win.check_and_accept(5));
        assert!(win.check_and_accept(3));
        assert!(!win.check_and_accept(5));
        assert!(!win.check_and_accept(3));
        assert!(win.check_and_accept(70));
        assert!(!win.check_and_accept(5));
        assert!(win.check_and_accept(10));
    }

    #[test]
    fn pair_req_and_resp_round_trip() {
        let client_pk = [0x11u8; 32];
        let req = encode_pair_req(&client_pk);
        assert_eq!(decode_pair_req(&req), Some(client_pk));

        let shared_secret = [0x22u8; 32];
        let server_pk = [0x33u8; 32];
        let server_key = [0x44u8; 32];
        let resp = seal_pair_resp(&shared_secret, "123456", &server_pk, &server_key);
        assert_eq!(
            open_pair_resp_with_secret(&shared_secret, "123456", &resp),
            Some(server_key)
        );
        assert_eq!(
            open_pair_resp_with_secret(&shared_secret, "654321", &resp),
            None
        );
    }
}
