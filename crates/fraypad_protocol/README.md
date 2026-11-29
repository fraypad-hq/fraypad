# fraypad_protocol

The wire format shared by the Fraypad client and server.

Control packets use a fixed 16-byte little-endian [`Packet`] wrapped in a
40-byte `ChaCha20-Poly1305` AEAD datagram (`8B seq | 16B ciphertext | 16B tag`)
and checked against a 64-packet sliding [`ReplayWindow`]. Pairing uses X25519
(`PairReq` and `PairResp`), and LAN `Announce` replies append an 8-byte server
identity fingerprint plus up to 48 UTF-8 bytes of server name.

Input events are encoded with Linux evdev codes as a transport detail: each
backend (Linux `uinput` today, a native driver elsewhere) maps these codes onto
its own device semantics, keeping the protocol backend-agnostic.

See the crate-level docs for the full field-by-field layout, and the `codes`
module for the named event codes and routing helpers.

Licensed Apache-2.0.
