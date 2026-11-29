use std::fs::{File, OpenOptions};
use std::io::{ErrorKind, IsTerminal, Write};
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::process::Command;

use anyhow::{Context, Result, bail};

const UINPUT_PATH: &str = "/dev/uinput";
const RULE_PATH: &str = "/etc/udev/rules.d/99-fraypad.rules";
const RULE_CONTENT: &str =
    "KERNEL==\"uinput\", SUBSYSTEM==\"misc\", TAG+=\"uaccess\", OPTIONS+=\"static_node=uinput\"\n";

#[derive(Clone, Copy)]
enum RuleAction {
    Install,
    Uninstall,
}

impl RuleAction {
    const fn subcommand(self) -> &'static str {
        match self {
            Self::Install => "install-rule",
            Self::Uninstall => "uninstall-rule",
        }
    }
}

pub fn install_rule(elevated: bool) -> Result<()> {
    run_rule_action(
        Path::new(RULE_PATH),
        RuleAction::Install,
        elevated,
        reload_udev,
    )
}

pub fn uninstall_rule(elevated: bool) -> Result<()> {
    run_rule_action(
        Path::new(RULE_PATH),
        RuleAction::Uninstall,
        elevated,
        reload_udev,
    )
}

pub fn ensure_uinput_access() -> Result<()> {
    ensure_uinput_access_with(
        || open_uinput().map(|_| ()),
        std::io::stdin().is_terminal(),
        prompt_install_rule,
        || install_rule(false),
    )
}

fn prompt_install_rule() -> Result<bool> {
    eprint!(
        "Cannot open {UINPUT_PATH}: permission denied.\nInstall udev rule ({RULE_PATH}) for /dev/uinput access? [y/N] "
    );
    let _ = std::io::stderr().flush();

    let mut answer = String::new();
    std::io::stdin()
        .read_line(&mut answer)
        .context("Failed to read response from stdin")?;
    Ok(matches!(
        answer.trim().to_ascii_lowercase().as_str(),
        "y" | "yes"
    ))
}

fn ensure_uinput_access_with(
    mut check_open: impl FnMut() -> std::io::Result<()>,
    is_tty: bool,
    mut prompt: impl FnMut() -> Result<bool>,
    mut install: impl FnMut() -> Result<()>,
) -> Result<()> {
    let Err(err) = check_open() else {
        return Ok(());
    };

    if err.kind() == ErrorKind::NotFound {
        bail!(
            "{UINPUT_PATH} not found. Is the uinput kernel module loaded? Try 'sudo modprobe uinput'."
        );
    }

    if err.kind() != ErrorKind::PermissionDenied {
        return Err(err).with_context(|| format!("Failed to open {UINPUT_PATH}"));
    }

    if !is_tty {
        bail!(
            "Cannot open {UINPUT_PATH}: permission denied. Run 'fraypad install-rule' to grant access."
        );
    }

    if !prompt()? {
        bail!(
            "Cannot open {UINPUT_PATH}: permission denied. Run 'fraypad install-rule' to grant access."
        );
    }

    install()?;

    check_open().with_context(|| {
        format!(
            "Still cannot open {UINPUT_PATH} after installing {RULE_PATH} (you may need to log out and back in, or run 'sudo modprobe uinput')"
        )
    })?;
    Ok(())
}

fn open_uinput() -> std::io::Result<File> {
    OpenOptions::new().read(true).write(true).open(UINPUT_PATH)
}

fn run_rule_action(
    rule_path: &Path,
    action: RuleAction,
    elevated: bool,
    reload: impl FnOnce() -> Result<()>,
) -> Result<()> {
    let io_result = match action {
        RuleAction::Install => std::fs::write(rule_path, RULE_CONTENT),
        RuleAction::Uninstall => match std::fs::remove_file(rule_path) {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == ErrorKind::NotFound => {
                println!("Rule {} is not installed.", rule_path.display());
                return Ok(());
            }
            Err(e) => Err(e),
        },
    };

    match io_result {
        Ok(()) => {
            reload()?;
            match action {
                RuleAction::Install => {
                    println!("Installed {} and reloaded udev.", rule_path.display());
                }
                RuleAction::Uninstall => {
                    println!("Removed {} and reloaded udev.", rule_path.display());
                }
            }
            Ok(())
        }
        Err(e) if e.kind() == ErrorKind::PermissionDenied && !elevated => escalate(action),
        Err(e) => Err(e).with_context(|| format!("Failed to update {}", rule_path.display())),
    }
}

fn escalate(action: RuleAction) -> Result<()> {
    let exe = std::env::current_exe().context("Failed to resolve current executable path")?;
    let escalator = find_escalator()
        .context("Root privileges required (none of sudo, doas, or pkexec found in PATH)")?;

    let status = Command::new(escalator)
        .arg(exe)
        .args([action.subcommand(), "--elevated"])
        .status()
        .with_context(|| format!("Failed to run {escalator}"))?;

    if !status.success() {
        bail!(
            "{escalator} {} exited with status {}",
            action.subcommand(),
            status.code().unwrap_or(1)
        );
    }
    Ok(())
}

fn find_escalator() -> Option<&'static str> {
    let path_var = std::env::var_os("PATH")?;
    let dirs: Vec<_> = std::env::split_paths(&path_var).collect();
    let order = if std::io::stdin().is_terminal() {
        ["sudo", "doas", "pkexec"]
    } else {
        ["pkexec", "sudo", "doas"]
    };
    order
        .into_iter()
        .find(|bin| dirs.iter().any(|dir| is_executable(&dir.join(bin))))
}

fn is_executable(path: &Path) -> bool {
    std::fs::metadata(path).is_ok_and(|m| m.is_file() && (m.permissions().mode() & 0o111 != 0))
}

fn reload_udev() -> Result<()> {
    run_udevadm(&["control", "--reload-rules"])?;
    run_udevadm(&[
        "trigger",
        "--subsystem-match=misc",
        "--sysname-match=uinput",
    ])?;
    let _ = Command::new("udevadm")
        .args(["settle", "--timeout=5"])
        .status();
    Ok(())
}

fn run_udevadm(args: &[&str]) -> Result<()> {
    let status = Command::new("udevadm")
        .args(args)
        .status()
        .with_context(|| format!("Failed to execute udevadm {}", args.join(" ")))?;
    if !status.success() {
        bail!(
            "udevadm {} failed with status {}",
            args.join(" "),
            status.code().unwrap_or(1)
        );
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    #[test]
    fn install_and_uninstall_rule_writes_and_removes_file() {
        let dir = std::env::temp_dir().join(format!("fraypad-udev-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let rule_path = dir.join("99-fraypad.rules");

        let reloads = Cell::new(0);
        run_rule_action(&rule_path, RuleAction::Install, true, || {
            reloads.set(reloads.get() + 1);
            Ok(())
        })
        .unwrap();
        assert_eq!(std::fs::read_to_string(&rule_path).unwrap(), RULE_CONTENT);
        assert_eq!(reloads.get(), 1);

        run_rule_action(&rule_path, RuleAction::Uninstall, true, || {
            reloads.set(reloads.get() + 1);
            Ok(())
        })
        .unwrap();
        assert!(!rule_path.exists());
        assert_eq!(reloads.get(), 2);

        // Uninstalling a missing rule is a no-op without calling reload.
        run_rule_action(&rule_path, RuleAction::Uninstall, true, || {
            reloads.set(reloads.get() + 1);
            Ok(())
        })
        .unwrap();
        assert_eq!(reloads.get(), 2);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn ensure_uinput_succeeds_when_already_accessible() {
        let prompted = Cell::new(false);
        let installed = Cell::new(false);
        ensure_uinput_access_with(
            || Ok(()),
            true,
            || {
                prompted.set(true);
                Ok(true)
            },
            || {
                installed.set(true);
                Ok(())
            },
        )
        .unwrap();
        assert!(!prompted.get());
        assert!(!installed.get());
    }

    #[test]
    fn ensure_uinput_reports_missing_device() {
        let err = ensure_uinput_access_with(
            || Err(std::io::Error::from(ErrorKind::NotFound)),
            true,
            || Ok(true),
            || Ok(()),
        )
        .unwrap_err();
        assert!(err.to_string().contains("modprobe uinput"), "{err}");
    }

    #[test]
    fn ensure_uinput_non_tty_suggests_install_rule() {
        let prompted = Cell::new(false);
        let err = ensure_uinput_access_with(
            || Err(std::io::Error::from(ErrorKind::PermissionDenied)),
            false,
            || {
                prompted.set(true);
                Ok(true)
            },
            || Ok(()),
        )
        .unwrap_err();
        assert!(!prompted.get());
        assert!(err.to_string().contains("fraypad install-rule"), "{err}");
    }

    #[test]
    fn ensure_uinput_tty_declined_does_not_install() {
        let installed = Cell::new(false);
        let err = ensure_uinput_access_with(
            || Err(std::io::Error::from(ErrorKind::PermissionDenied)),
            true,
            || Ok(false),
            || {
                installed.set(true);
                Ok(())
            },
        )
        .unwrap_err();
        assert!(!installed.get());
        assert!(err.to_string().contains("fraypad install-rule"), "{err}");
    }

    #[test]
    fn ensure_uinput_tty_accepted_installs_and_retries() {
        let attempts = Cell::new(0);
        let installed = Cell::new(false);
        ensure_uinput_access_with(
            || {
                let n = attempts.get();
                attempts.set(n + 1);
                if n == 0 {
                    Err(std::io::Error::from(ErrorKind::PermissionDenied))
                } else {
                    Ok(())
                }
            },
            true,
            || Ok(true),
            || {
                installed.set(true);
                Ok(())
            },
        )
        .unwrap();
        assert!(installed.get());
        assert_eq!(attempts.get(), 2);
    }

    #[test]
    fn ensure_uinput_tty_accepted_reports_persistent_failure() {
        let err = ensure_uinput_access_with(
            || Err(std::io::Error::from(ErrorKind::PermissionDenied)),
            true,
            || Ok(true),
            || Ok(()),
        )
        .unwrap_err();
        assert!(err.to_string().contains("Still cannot open"), "{err}");
    }
}
