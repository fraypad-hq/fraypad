use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::process::Command;

use anyhow::{Context, Result, bail};

use crate::udev;

const SERVICE_NAME: &str = "fraypad.service";

pub fn config_dir() -> PathBuf {
    std::env::var_os("XDG_CONFIG_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join(".config"))
        })
        .unwrap_or_else(std::env::temp_dir)
}

fn service_unit_path() -> PathBuf {
    config_dir().join("systemd").join("user").join(SERVICE_NAME)
}

fn format_exec_target(exe: &Path) -> String {
    if matches!(
        exe.parent().and_then(|p| p.to_str()),
        Some("/usr/bin" | "/usr/local/bin")
    ) && let Some(name) = exe.file_name().and_then(|n| n.to_str())
    {
        return name.to_string();
    }
    format!("\"{}\"", exe.display())
}

fn render_unit_file(exe: &Path) -> String {
    format!(
        "[Unit]\n\
         Description=Fraypad virtual gamepad and input server\n\
         After=graphical-session.target\n\
         \n\
         [Service]\n\
         ExecStart={}\n\
         Restart=on-failure\n\
         RestartSec=3\n\
         \n\
         [Install]\n\
         WantedBy=default.target\n",
        format_exec_target(exe)
    )
}

pub fn heal_stale_service_path() {
    let unit_path = service_unit_path();
    let Ok(content) = std::fs::read_to_string(&unit_path) else {
        return;
    };
    let Some(exec_line) = content.lines().find(|l| l.starts_with("ExecStart=")) else {
        return;
    };
    let raw = exec_line["ExecStart=".len()..].trim();
    let target = raw.trim_matches('"');
    if !target.contains('/') || Path::new(target).is_file() {
        return;
    }
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    if std::fs::write(&unit_path, render_unit_file(&exe)).is_ok() {
        let _ = run_systemctl(&["--user", "daemon-reload"]);
    }
}

pub fn install_service() -> Result<()> {
    udev::ensure_uinput_access()?;
    let exe = std::env::current_exe().context("Failed to resolve current executable path")?;
    let unit_path = service_unit_path();
    install_service_to(&unit_path, &exe, run_systemctl)
}

pub fn uninstall_service() -> Result<()> {
    let unit_path = service_unit_path();
    uninstall_service_to(&unit_path, run_systemctl)
}

fn install_service_to(
    unit_path: &Path,
    exe: &Path,
    mut systemctl: impl FnMut(&[&str]) -> Result<()>,
) -> Result<()> {
    if let Some(parent) = unit_path.parent() {
        std::fs::create_dir_all(parent)
            .with_context(|| format!("Failed to create {}", parent.display()))?;
    }
    std::fs::write(unit_path, render_unit_file(exe))
        .with_context(|| format!("Failed to write {}", unit_path.display()))?;

    systemctl(&["--user", "daemon-reload"])?;
    systemctl(&["--user", "enable", "--now", SERVICE_NAME])?;

    println!(
        "Installed {} and enabled {SERVICE_NAME}.",
        unit_path.display()
    );
    println!("Run 'fraypad pair' anytime to show the QR code and pairing PIN.");
    println!("Tip: install 'fraypad-tray' for a desktop tray icon (hover for PIN, click for QR).");
    Ok(())
}

fn uninstall_service_to(
    unit_path: &Path,
    mut systemctl: impl FnMut(&[&str]) -> Result<()>,
) -> Result<()> {
    let _ = systemctl(&["--user", "disable", "--now", SERVICE_NAME]);

    let dropin_dir = unit_path.with_file_name("fraypad.service.d");
    let _ = std::fs::remove_file(dropin_dir.join("no-kbm.conf"));
    let _ = std::fs::remove_dir(&dropin_dir);

    match std::fs::remove_file(unit_path) {
        Ok(()) => {}
        Err(e) if e.kind() == ErrorKind::NotFound => {
            println!("Service {} is not installed.", unit_path.display());
            return Ok(());
        }
        Err(e) => {
            return Err(e).with_context(|| format!("Failed to remove {}", unit_path.display()));
        }
    }

    let _ = systemctl(&["--user", "daemon-reload"]);
    println!(
        "Removed {} and disabled {SERVICE_NAME}.",
        unit_path.display()
    );
    Ok(())
}

fn run_systemctl(args: &[&str]) -> Result<()> {
    let status = Command::new("systemctl")
        .args(args)
        .status()
        .with_context(|| format!("Failed to execute systemctl {}", args.join(" ")))?;
    if !status.success() {
        bail!(
            "systemctl {} failed with status {}",
            args.join(" "),
            status.code().unwrap_or(1)
        );
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn install_and_uninstall_service_writes_and_removes_unit() {
        let dir = std::env::temp_dir().join(format!("fraypad-service-test-{}", std::process::id()));
        let unit_path = dir.join("systemd/user/fraypad.service");
        let exe = Path::new("/usr/bin/fraypad");

        let mut calls: Vec<Vec<String>> = Vec::new();
        install_service_to(&unit_path, exe, |args| {
            calls.push(args.iter().map(|s| (*s).to_string()).collect());
            Ok(())
        })
        .unwrap();

        let content = std::fs::read_to_string(&unit_path).unwrap();
        assert!(content.contains("ExecStart=fraypad\n"));
        assert!(content.contains("WantedBy=default.target"));
        assert_eq!(
            format_exec_target(Path::new("/home/user/.cargo/bin/fraypad")),
            "\"/home/user/.cargo/bin/fraypad\""
        );
        assert_eq!(
            calls,
            vec![
                vec!["--user", "daemon-reload"],
                vec!["--user", "enable", "--now", "fraypad.service"],
            ]
        );

        let dropin_dir = unit_path.with_file_name("fraypad.service.d");
        std::fs::create_dir_all(&dropin_dir).unwrap();
        let dropin_file = dropin_dir.join("no-kbm.conf");
        std::fs::write(&dropin_file, "[Service]\nExecStart=\n").unwrap();

        calls.clear();
        uninstall_service_to(&unit_path, |args| {
            calls.push(args.iter().map(|s| (*s).to_string()).collect());
            Ok(())
        })
        .unwrap();
        assert!(!unit_path.exists());
        assert!(!dropin_file.exists());
        assert!(!dropin_dir.exists());
        assert_eq!(
            calls,
            vec![
                vec!["--user", "disable", "--now", "fraypad.service"],
                vec!["--user", "daemon-reload"],
            ]
        );

        // Uninstalling when missing is a no-op.
        uninstall_service_to(&unit_path, |_| Ok(())).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
