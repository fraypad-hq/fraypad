# fraypad-tray

Minimal system tray companion for [Fraypad](https://github.com/fraypad-hq/fraypad).

- **Hover:** shows your LAN `IP:port` and current 6-digit pairing PIN.
- **Click:** opens a compact QR code + PIN popup.
- **Right-click:** toggle **Start on login** (`~/.config/autostart/`) or quit.

Attaches to a running `fraypad` server / `systemd` service automatically, or spawns `fraypad` in the background if none is running.

```sh
cargo install fraypad-tray
fraypad-tray
```
