use anyhow::{Context, Result};
use evdev::{
    AbsInfo, AbsoluteAxisCode, AttributeSet, FFEffectCode, InputEvent, KeyCode, RelativeAxisCode,
    UinputAbsSetup, uinput::VirtualDevice,
};
use fraypad_protocol::codes;

const GAMEPAD_KEYS: &[KeyCode] = &[
    KeyCode::BTN_SOUTH,
    KeyCode::BTN_EAST,
    KeyCode::BTN_NORTH,
    KeyCode::BTN_WEST,
    KeyCode::BTN_TL,
    KeyCode::BTN_TR,
    KeyCode::BTN_SELECT,
    KeyCode::BTN_START,
    KeyCode::BTN_MODE,
    KeyCode::BTN_THUMBL,
    KeyCode::BTN_THUMBR,
];

const MOUSEBOARD_KEYS: &[KeyCode] = &[
    KeyCode::BTN_LEFT,
    KeyCode::BTN_RIGHT,
    KeyCode::BTN_MIDDLE,
    KeyCode::KEY_A,
    KeyCode::KEY_B,
    KeyCode::KEY_C,
    KeyCode::KEY_D,
    KeyCode::KEY_E,
    KeyCode::KEY_F,
    KeyCode::KEY_G,
    KeyCode::KEY_H,
    KeyCode::KEY_I,
    KeyCode::KEY_J,
    KeyCode::KEY_K,
    KeyCode::KEY_L,
    KeyCode::KEY_M,
    KeyCode::KEY_N,
    KeyCode::KEY_O,
    KeyCode::KEY_P,
    KeyCode::KEY_Q,
    KeyCode::KEY_R,
    KeyCode::KEY_S,
    KeyCode::KEY_T,
    KeyCode::KEY_U,
    KeyCode::KEY_V,
    KeyCode::KEY_W,
    KeyCode::KEY_X,
    KeyCode::KEY_Y,
    KeyCode::KEY_Z,
    KeyCode::KEY_0,
    KeyCode::KEY_1,
    KeyCode::KEY_2,
    KeyCode::KEY_3,
    KeyCode::KEY_4,
    KeyCode::KEY_5,
    KeyCode::KEY_6,
    KeyCode::KEY_7,
    KeyCode::KEY_8,
    KeyCode::KEY_9,
    KeyCode::KEY_GRAVE,
    KeyCode::KEY_MINUS,
    KeyCode::KEY_EQUAL,
    KeyCode::KEY_LEFTBRACE,
    KeyCode::KEY_RIGHTBRACE,
    KeyCode::KEY_BACKSLASH,
    KeyCode::KEY_SEMICOLON,
    KeyCode::KEY_APOSTROPHE,
    KeyCode::KEY_COMMA,
    KeyCode::KEY_DOT,
    KeyCode::KEY_SLASH,
    KeyCode::KEY_ESC,
    KeyCode::KEY_TAB,
    KeyCode::KEY_CAPSLOCK,
    KeyCode::KEY_ENTER,
    KeyCode::KEY_BACKSPACE,
    KeyCode::KEY_SPACE,
    KeyCode::KEY_LEFTSHIFT,
    KeyCode::KEY_RIGHTSHIFT,
    KeyCode::KEY_LEFTCTRL,
    KeyCode::KEY_RIGHTCTRL,
    KeyCode::KEY_LEFTALT,
    KeyCode::KEY_RIGHTALT,
    KeyCode::KEY_LEFTMETA,
    KeyCode::KEY_RIGHTMETA,
    KeyCode::KEY_COMPOSE,
    KeyCode::KEY_F1,
    KeyCode::KEY_F2,
    KeyCode::KEY_F3,
    KeyCode::KEY_F4,
    KeyCode::KEY_F5,
    KeyCode::KEY_F6,
    KeyCode::KEY_F7,
    KeyCode::KEY_F8,
    KeyCode::KEY_F9,
    KeyCode::KEY_F10,
    KeyCode::KEY_F11,
    KeyCode::KEY_F12,
    KeyCode::KEY_SYSRQ,
    KeyCode::KEY_SCROLLLOCK,
    KeyCode::KEY_PAUSE,
    KeyCode::KEY_INSERT,
    KeyCode::KEY_DELETE,
    KeyCode::KEY_HOME,
    KeyCode::KEY_END,
    KeyCode::KEY_PAGEUP,
    KeyCode::KEY_PAGEDOWN,
    KeyCode::KEY_UP,
    KeyCode::KEY_DOWN,
    KeyCode::KEY_LEFT,
    KeyCode::KEY_RIGHT,
    KeyCode::KEY_NUMLOCK,
    KeyCode::KEY_KPSLASH,
    KeyCode::KEY_KPASTERISK,
    KeyCode::KEY_KPMINUS,
    KeyCode::KEY_KPPLUS,
    KeyCode::KEY_KPENTER,
    KeyCode::KEY_KP0,
    KeyCode::KEY_KP1,
    KeyCode::KEY_KP2,
    KeyCode::KEY_KP3,
    KeyCode::KEY_KP4,
    KeyCode::KEY_KP5,
    KeyCode::KEY_KP6,
    KeyCode::KEY_KP7,
    KeyCode::KEY_KP8,
    KeyCode::KEY_KP9,
    KeyCode::KEY_KPDOT,
    KeyCode::KEY_PLAYPAUSE,
    KeyCode::KEY_STOPCD,
    KeyCode::KEY_PREVIOUSSONG,
    KeyCode::KEY_NEXTSONG,
    KeyCode::KEY_MUTE,
    KeyCode::KEY_VOLUMEDOWN,
    KeyCode::KEY_VOLUMEUP,
];

const NEUTRAL_KEYS: &[u16] = &[
    codes::BTN_SOUTH,
    codes::BTN_EAST,
    codes::BTN_NORTH,
    codes::BTN_WEST,
    codes::BTN_TL,
    codes::BTN_TR,
    codes::BTN_SELECT,
    codes::BTN_START,
    codes::BTN_MODE,
    codes::BTN_THUMBL,
    codes::BTN_THUMBR,
];

const NEUTRAL_AXES: &[u16] = &[
    codes::ABS_X,
    codes::ABS_Y,
    codes::ABS_RX,
    codes::ABS_RY,
    codes::ABS_Z,
    codes::ABS_RZ,
    codes::ABS_HAT0X,
    codes::ABS_HAT0Y,
];

pub fn build_gamepad(player_num: usize) -> Result<VirtualDevice> {
    let mut keys = AttributeSet::new();
    for &key in GAMEPAD_KEYS {
        keys.insert(key);
    }

    let mut ff = AttributeSet::new();
    ff.insert(FFEffectCode::FF_RUMBLE);

    let stick_setup = AbsInfo::new(0, -32768, 32767, 16, 128, 0);
    let trigger_setup = AbsInfo::new(0, 0, 255, 0, 0, 0);
    let hat_setup = AbsInfo::new(0, -1, 1, 0, 0, 0);

    let name = format!("Fraypad Gamepad (P{})", player_num + 1);
    let input_id = evdev::InputId::new(evdev::BusType::BUS_USB, 0x045E, 0x028E, 0x0110);

    VirtualDevice::builder()?
        .name(&name)
        .input_id(input_id)
        .with_keys(&keys)?
        .with_ff(&ff)?
        .with_ff_effects_max(16)
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_X, stick_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Y, stick_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RX, stick_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_RY, stick_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_Z, trigger_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(
            AbsoluteAxisCode::ABS_RZ,
            trigger_setup,
        ))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0X, hat_setup))?
        .with_absolute_axis(&UinputAbsSetup::new(AbsoluteAxisCode::ABS_HAT0Y, hat_setup))?
        .build()
        .context("Failed to build virtual gamepad. Do you have uinput permissions?")
}

pub fn build_mouseboard() -> Result<VirtualDevice> {
    let mut keys = AttributeSet::new();
    for &key in MOUSEBOARD_KEYS {
        keys.insert(key);
    }

    let mut axes = AttributeSet::new();
    axes.insert(RelativeAxisCode::REL_X);
    axes.insert(RelativeAxisCode::REL_Y);
    axes.insert(RelativeAxisCode::REL_WHEEL);
    axes.insert(RelativeAxisCode::REL_HWHEEL);

    VirtualDevice::builder()?
        .name("Fraypad MouseBoard")
        .with_keys(&keys)?
        .with_relative_axes(&axes)?
        .build()
        .context("Failed to build virtual mouseboard. Do you have uinput permissions?")
}

pub fn neutral_events() -> Vec<InputEvent> {
    let mut events = Vec::with_capacity(NEUTRAL_KEYS.len() + NEUTRAL_AXES.len() + 1);
    for &code in NEUTRAL_KEYS {
        events.push(InputEvent::new(codes::EV_KEY, code, 0));
    }
    for &code in NEUTRAL_AXES {
        events.push(InputEvent::new(codes::EV_ABS, code, 0));
    }
    events.push(InputEvent::new(codes::EV_SYN, 0, 0));
    events
}

pub fn neutral_kbm_events() -> Vec<InputEvent> {
    let mut events = Vec::with_capacity(MOUSEBOARD_KEYS.len() + 1);
    for &key in MOUSEBOARD_KEYS {
        events.push(InputEvent::new(codes::EV_KEY, key.code(), 0));
    }
    events.push(InputEvent::new(codes::EV_SYN, 0, 0));
    events
}
