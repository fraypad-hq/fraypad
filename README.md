<p align="center">
  <img src="assets/logo.svg" alt="Fraypad logo" width="144" />
</p>

# Fraypad

<p>
  <a href="https://github.com/fraypad-hq/fraypad/releases"><img src="https://img.shields.io/github/v/release/fraypad-hq/fraypad?style=for-the-badge" alt="GitHub Release" /></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.fraypad.app%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ffraypad-hq%2Ffraypad%22%7D"><img src="https://img.shields.io/badge/Get_it_on-Obtainium-7D5260?style=for-the-badge" alt="Get it on Obtainium" /></a>
</p>

Turn your phone into a wireless Xbox 360 controller, trackpad, and keyboard for Linux.

A lightweight Rust server on your PC receives 16-byte UDP packets from the phone app and creates virtual `uinput` devices spoofed as Microsoft Xbox 360 controllers (plus a shared keyboard/mouse), so games pick them up with zero extra configuration.

<p align="center">
  <img src="assets/pad-view.png" alt="Fraypad gamepad view" width="49%" />
  <img src="assets/keyboard-view.png" alt="Fraypad keyboard and trackpad view" width="49%" />
</p>

```mermaid
flowchart LR
    Phone["Phone (KMP app), kmp/composeApp"] -->|"UDP :54321 (inputs, discover)"| Server["PC (fraypad server), crates/server_evdev"]
    Server -->|"handshake, pong, rumble, announce"| Phone
    Server -->|"uinput"| Devices["4x virtual X360 pad + MouseBoard"]
```

## Quick start

### 1. Allow `uinput` access on Linux

```sh
sudo bash -c 'cat > /etc/udev/rules.d/99-fraypad.rules <<EOF
KERNEL=="uinput", MODE="0660", GROUP="input", OPTIONS+="static_node=uinput"
EOF'
sudo usermod -aG input "$USER"   # log out and back in once
```

### 2. Run the server

Install from crates.io or grab the tarball from [Releases](https://github.com/fraypad-hq/fraypad/releases):

```sh
cargo install fraypad
fraypad --port 54321
# Server listening on 0.0.0.0:54321
```

Options:
- `-b, --bind <ADDR>`: bind address (default `0.0.0.0`)
- `-p, --port <PORT>`: UDP port (default `54321`)

Make sure your firewall allows inbound `UDP 54321` on your LAN. Each `Fraypad Gamepad (P1..P4)` appears when a client connects and is torn down when it disconnects.

### 3. Run the phone (or desktop) app

Download `fraypad-android.apk` from [Releases](https://github.com/fraypad-hq/fraypad/releases), or build from source:

```sh
just apk
adb install -r kmp/composeApp/build/outputs/apk/release/composeApp-release.apk
```

To run the desktop client instead:

```sh
cd kmp && ./gradlew :composeApp:run
```

On first launch, the Settings overlay opens and scans the LAN for running servers. Pick a discovered server to connect, or turn on Manual IP Entry to type an `IP:port` directly.

## Controls & features

In gamepad mode, you get analog sticks (tap for L3/R3), swipeable face buttons and D-pad, analog or digital `LT` / `RT` triggers, gyro tilt steering, and force-feedback rumble.

Tap `Layout` in the bottom bar to drag or resize the sticks, D-pad, face buttons, shoulders, and menu bar, and save, import, or export named layout slots.

Tap `KBM` to switch to a multi-touch trackpad (tap to left-click, two-finger tap to right-click, two-finger drag to scroll) and QWERTY keyboard. Active inputs reset when you switch modes.

## Repository layout

| Path | Purpose |
| --- | --- |
| `crates/fraypad_protocol` | Fixed 16-byte UDP wire format and `evdev` constants. |
| `crates/fraypad_server_core` | Backend-agnostic session table, sequence checks, and rumble routing. |
| `crates/server_evdev` | Linux `fraypad` server binary (`poll()` + `uinput`). |
| `kmp/` | Compose Multiplatform client (Android + Desktop). |
| `justfile` | Build, test, screenshot, and release recipes (`just --list`). |

## Protocol

Everything on the wire is a 16-byte little-endian `Packet`:

```
offset  size  field        meaning
  0      2    magic        0xF3A9
  2      1    version      protocol version (1)
  3      1    kind         PacketKind discriminant
  4      2    player_id    controller slot (0..=3)
  6      2    seq_id       wrapping per-route sequence (Input only)
  8      2    event_type   evdev type (bit 15 = KBM route) / weak rumble
 10      2    code         evdev code / strong rumble
 12      4    value        evdev value / payload / rumble duration (ms)
```

The server keys sessions by source `SocketAddr`, so clients cannot spoof inputs into another player's slot.

## Credits

The Fraypad logo is adapted from Ferris the Crab by Karen Rustad Tölva (<https://rustacean.net/>), released under the CC0 public domain dedication.

## License

Apache-2.0. See [LICENSE](LICENSE).
