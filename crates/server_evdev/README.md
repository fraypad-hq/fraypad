# fraypad

Linux `uinput`/`evdev` UDP server for [Fraypad](https://github.com/fraypad-hq/fraypad).

Creates up to four virtual Xbox 360 gamepads (with force-feedback rumble) plus
a shared virtual keyboard and mouse over `uinput`.

## Usage

```sh
cargo install fraypad
fraypad --port 54321
```

See the [repository README](https://github.com/fraypad-hq/fraypad#readme) for
`udev` permissions and client setup.
