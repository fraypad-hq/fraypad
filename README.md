<p align="center">
  <img src="assets/logo.svg" alt="Fraypad logo" width="144" />
</p>

# Fraypad

<p>
  <a href="https://github.com/fraypad-hq/fraypad/releases"><img src="https://img.shields.io/github/v/release/fraypad-hq/fraypad?style=for-the-badge" alt="GitHub Release" /></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.fraypad.app%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ffraypad-hq%2Ffraypad%22%7D"><img src="https://img.shields.io/badge/Get_it_on-Obtainium-7D5260?style=for-the-badge" alt="Get it on Obtainium" /></a>
</p>

Turn your phone into a wireless Xbox 360 controller, trackpad, and keyboard for Linux.

A lightweight Rust server on your PC receives authenticated, `ChaCha20-Poly1305` encrypted UDP packets from the phone app and creates virtual `uinput` devices spoofed as Microsoft Xbox 360 controllers (plus a shared keyboard and mouse), so games pick them up with zero extra configuration.

<p align="center">
  <img src="assets/pad-view.png" alt="Fraypad gamepad view" width="49%" />
  <img src="assets/keyboard-view.png" alt="Fraypad keyboard and trackpad view" width="49%" />
</p>

https://github.com/user-attachments/assets/be9c0295-51b5-4c5b-bdb4-984f0313ffc6

<p align="center"><sub>Demo: playing Hollow Knight on Fraypad. The screen on the top right is a mirror of my phone.</sub></p>

## Quick start

### 1. Install and run the server

Install via your package manager, crates.io, or a release binary from [Releases](https://github.com/fraypad-hq/fraypad/releases):

- **Arch Linux (AUR):** `yay -S fraypad-bin`
- **Debian / Ubuntu / Fedora / openSUSE:** download the `.deb` or `.rpm` from [Releases](https://github.com/fraypad-hq/fraypad/releases)
- **crates.io:** `cargo install fraypad` (add `--features tray` to also install `fraypad-tray`)

Then start the server:

```sh
fraypad
```

If `/dev/uinput` is not yet accessible, `fraypad` prompts to install the `uaccess` udev rule (`/etc/udev/rules.d/99-fraypad.rules`) automatically. You can also manage the rule or a `systemd` user service directly:

- `fraypad install-rule` / `fraypad uninstall-rule`: install or remove the `/dev/uinput` `uaccess` udev rule
- `fraypad install-service` / `fraypad uninstall-service`: enable or remove the auto-start `systemd --user` service
- `fraypad pair`: print the LAN IP, QR code, and current pairing PIN for a running server or service
- `fraypad-tray`: optional desktop system tray (included in `.deb`, `.rpm`, and AUR, or via `cargo install fraypad --features tray`) — hover for PIN, click for QR, and toggle **Start on login** or **Gamepad-only (No KBM)**

On startup, `fraypad` prints your LAN IP, a terminal QR code, and a 6-digit pairing PIN (rotating every 5 minutes). If port `54321` is already in use and `--port` was not passed, it falls back across `54321..=54325`.

Options:
- `-b, --bind <ADDR>`: bind address (default `0.0.0.0`)
- `-p, --port <PORT>`: UDP port (default `54321`)
- `--no-kbm` / `--gamepad-only`: disable the virtual keyboard and mouse (the app hides its `KBM` toggle automatically)
- `--no-discover`: disable LAN `Discover`/`Announce` broadcasts
- `--rekey`: regenerate the persistent pairing key in `$XDG_CONFIG_HOME/fraypad/server.key`

Make sure your firewall allows inbound UDP on your chosen port (default `54321`):

```sh
# Ubuntu / Debian (ufw)
sudo ufw allow 54321/udp

# Fedora / openSUSE (firewalld)
sudo firewall-cmd --add-port=54321/udp --permanent && sudo firewall-cmd --reload
```

Each `Fraypad Gamepad (P1..P4)` appears when a client connects and is torn down when it disconnects.

### 2. Run the phone (or desktop) app

Download `fraypad-android.apk` from [Releases](https://github.com/fraypad-hq/fraypad/releases), or build from source:

```sh
just apk
adb install -r kmp/composeApp/build/outputs/apk/release/composeApp-release.apk
```

To run the desktop client instead:

```sh
cd kmp && ./gradlew :composeApp:run
```

On first launch, the app opens a portrait pairing screen and scans the LAN for running servers. Enter the 6-digit PIN shown by the server or tap `Scan QR Code`, then it switches to landscape gamepad mode. Subsequent launches auto-connect to your paired server and re-scan by pinned server identity if its IP or port changes.

## Controls & features

In gamepad mode, you get analog sticks (tap for L3/R3), swipeable face buttons and D-pad, analog or digital `LT` / `RT` triggers, gyro tilt (configurable target stick, axis, roll or yaw style, and per-axis sensitivity), and force-feedback rumble.

Tap `Layout` in the bottom bar to drag or resize the sticks, D-pad, face buttons, shoulders, and menu bar, and save, import, or export named layout slots.

Tap `KBM` to switch to a multi-touch trackpad (tap to left-click, two-finger tap to right-click, two-finger drag to scroll) and QWERTY keyboard. Active inputs reset when you switch modes.

## Repository layout

| Path | Purpose |
| --- | --- |
| `crates/fraypad_protocol` | 16-byte wire `Packet`, `ChaCha20-Poly1305` AEAD framing, replay window, and pairing helpers. |
| `crates/fraypad_server_core` | Backend-agnostic session table, sequence checks, and rumble routing. |
| `crates/server_evdev` | Linux `fraypad` server binary (`poll()` + `uinput`). |
| `kmp/` | Compose Multiplatform client (Android + Desktop). |
| `justfile` | Build, test, screenshot, and release recipes (`just --list`). |

## Protocol

Control messages use a 16-byte little-endian `Packet` wrapped in a 40-byte `ChaCha20-Poly1305` AEAD datagram (`8B seq | 16B ciphertext | 16B Poly1305 tag`) with a 64-packet sliding replay window:

```
offset  size  field        meaning
  0      2    magic        0xF3A9
  2      1    version      protocol version (1)
  3      1    kind         PacketKind discriminant
  4      2    player_id    controller slot (0..=3)
  6      2    seq_id       wrapping per-route sequence (Input only)
  8      2    event_type   evdev type (bit 15 = KBM route) / weak rumble
 10      2    code         evdev code / strong rumble
 12      4    value        evdev value / capability flags / rumble duration (ms)
```

Pairing uses X25519 key exchange protected by the server's 6-digit PIN (`PairReq`/`PairResp`) or direct key transfer via QR code (`fraypad://<ip>:<port>/<key>`). `Announce` appends an 8-byte SHA-256 server fingerprint and up to 48 UTF-8 bytes of server name. Once paired, all session packets are authenticated and encrypted with the shared key.

## Credits

The Fraypad logo is adapted from Ferris the Crab by Karen Rustad Tölva (<https://rustacean.net/>), released under the CC0 public domain dedication.

## License

Apache-2.0. See [LICENSE](LICENSE).
