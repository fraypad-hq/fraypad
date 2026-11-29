# fraypad_protocol

The wire format shared by the Fraypad client and server.

Packets exchanged over UDP start with a fixed 16-byte [`Packet`], little-endian on the wire, carrying a `magic` + `version` header so a receiver can reject garbage and stale clients before reading any other field. A `kind` field selects which of the remaining fields apply (`Hello`, `Welcome`, `Reject`, `Bye`, `Input`, `Heartbeat`, `Pong`, `Rumble`, `Resync`, `Discover`, `Announce`). `Announce` may append up to 48 UTF-8 bytes of server name after the 16-byte header.

Input events are encoded with Linux evdev codes. That is a transport detail
only: each backend (Linux `uinput` today, a native driver elsewhere) maps these
codes onto its own device semantics, so the protocol itself stays
backend-agnostic.

See the crate-level docs for the full field-by-field layout, and the `codes`
module for the named event codes and routing helpers.

Licensed Apache-2.0.
