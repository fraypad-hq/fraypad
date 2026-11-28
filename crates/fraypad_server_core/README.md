# fraypad_server_core

Backend-agnostic session management, sequence-number deduplication, input
routing, and force-feedback rumble polling for Fraypad servers.

Implement the [`Backend`] trait to target a platform-specific virtual input
device (such as Linux `uinput` in the `fraypad` binary crate).
