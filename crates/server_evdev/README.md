# fraypad

Linux `uinput`/`evdev` UDP server for [Fraypad](https://github.com/fraypad-hq/fraypad).

Creates up to four virtual Xbox 360 gamepads (with force-feedback rumble) plus
a shared virtual keyboard and mouse over `uinput`.

## Usage

```sh
cargo install fraypad
fraypad
```

On first run, `fraypad` offers to install the `/dev/uinput` udev rule if needed (`fraypad install-rule`). You can also set up auto-start via `systemd --user`:

```sh
fraypad install-service
fraypad pair
```

For a desktop system tray icon (hover for PIN, click for QR), install with the `tray` feature:

```sh
cargo install fraypad --features tray
fraypad-tray install-desktop   # optional: add to desktop app menu
fraypad-tray
```

See the [repository README](https://github.com/fraypad-hq/fraypad#readme) for
package downloads (`.deb`, `.rpm`, AUR) and client setup.
