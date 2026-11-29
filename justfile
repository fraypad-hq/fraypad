set shell := ["bash", "-euo", "pipefail", "-c"]

version := shell("sed -n 's/^version = \"\\(.*\\)\"/\\1/p' Cargo.toml | head -n 1")

# List available recipes
default:
    @just --list

# Run Gradle with JDK 21 auto-detected from sdkman
[private]
_gradle *args:
    #!/usr/bin/env bash
    set -euo pipefail
    if compgen -G "$HOME/.sdkman/candidates/java/21*" >/dev/null; then
        active_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
        if ! "$active_java" -version 2>&1 | grep -q 'version "21\.'; then
            export JAVA_HOME="$(compgen -G "$HOME/.sdkman/candidates/java/21*" | head -n 1)"
        fi
    fi
    ./kmp/gradlew -p kmp {{args}}

# Format Rust code
fmt:
    cargo fmt --all
    cargo fmt --manifest-path tray/Cargo.toml

# Run Rust fmt check, clippy, docs, and tests
check-rust:
    cargo fmt --all --check
    cargo clippy --workspace --all-targets -- -D warnings
    RUSTDOCFLAGS="-D warnings" cargo doc --workspace --no-deps
    cargo test --workspace

# Run tray crate fmt and clippy checks
check-tray:
    cargo fmt --manifest-path tray/Cargo.toml --check
    cargo clippy --manifest-path tray/Cargo.toml --all-targets -- -D warnings

# Run KMP desktop + Android unit tests
test-kmp:
    just _gradle :composeApp:desktopTest :composeApp:testReleaseUnitTest

# Run all checks and tests (Rust + KMP)
check: check-rust test-kmp

# Build Android release APK
apk:
    just _gradle :composeApp:assembleRelease
    @echo "APK: kmp/composeApp/build/outputs/apk/release/composeApp-release.apk"

# Run the Compose Desktop client
desktop:
    just _gradle :composeApp:run

# Regenerate README screenshots into assets/
screenshots:
    just _gradle :composeApp:desktopTest -Dfraypad.generateScreenshots=true --tests com.fraypad.app.ScreenshotGeneratorTest --rerun-tasks

# Build Linux server + Android APK release artifacts into dist/
release: apk
    #!/usr/bin/env bash
    set -euo pipefail
    mkdir -p dist
    echo "==> Building Linux server (v{{version}})"
    if rustup target list --installed | grep -qx "x86_64-unknown-linux-musl"; then
        cargo build --release --target x86_64-unknown-linux-musl -p fraypad
        LINUX_BIN="target/x86_64-unknown-linux-musl/release/fraypad"
    else
        cargo build --release -p fraypad
        LINUX_BIN="target/release/fraypad"
    fi
    cp "$LINUX_BIN" dist/fraypad-linux-x86_64
    tar -C dist -czf dist/fraypad-linux-x86_64.tar.gz fraypad-linux-x86_64
    cp kmp/composeApp/build/outputs/apk/release/composeApp-release.apk dist/fraypad-android.apk
    echo "==> Release artifacts in dist/:"
    ls -lh dist/fraypad-linux-x86_64 dist/fraypad-linux-x86_64.tar.gz dist/fraypad-android.apk

# Preflight, check, build, publish crates, tag, push, and create GitHub release
publish notes_file="":
    #!/usr/bin/env bash
    set -euo pipefail

    # 1. Preflight checks (fail fast before building)
    if [[ -n "$(git status --porcelain)" ]]; then
        echo "error: working tree is dirty; commit your changes first" >&2
        exit 1
    fi
    android_ver="$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' kmp/composeApp/build.gradle.kts | head -n 1)"
    if [[ "{{version}}" != "$android_ver" ]]; then
        echo "error: version mismatch: Cargo.toml={{version}} vs build.gradle.kts=$android_ver" >&2
        exit 1
    fi
    tray_ver="$(sed -n 's/^version = "\([^"]*\)".*/\1/p' tray/Cargo.toml | head -n 1)"
    if [[ "{{version}}" != "$tray_ver" ]]; then
        echo "error: version mismatch: Cargo.toml={{version}} vs tray/Cargo.toml=$tray_ver" >&2
        exit 1
    fi
    version_code="$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' kmp/composeApp/build.gradle.kts | head -n 1)"
    if [[ ! -f "fastlane/metadata/android/en-US/changelogs/$version_code.txt" ]]; then
        echo "error: missing fastlane changelog: fastlane/metadata/android/en-US/changelogs/$version_code.txt" >&2
        exit 1
    fi

    # 2. Run all checks and build release artifacts
    just check check-tray release

    # 3. Publish crates to crates.io in dependency order (idempotent)
    for crate in fraypad_protocol fraypad_server_core fraypad; do
        if curl -fsS -A "fraypad-release" "https://crates.io/api/v1/crates/$crate/{{version}}" >/dev/null 2>&1; then
            echo "==> $crate v{{version}} already on crates.io, skipping"
        else
            echo "==> Publishing $crate v{{version}} to crates.io"
            cargo publish -p "$crate"
        fi
    done
    if curl -fsS -A "fraypad-release" "https://crates.io/api/v1/crates/fraypad-tray/{{version}}" >/dev/null 2>&1; then
        echo "==> fraypad-tray v{{version}} already on crates.io, skipping"
    else
        echo "==> Publishing fraypad-tray v{{version}} to crates.io"
        cargo publish --manifest-path tray/Cargo.toml
    fi

    # 4. Tag and push (idempotent)
    if ! git rev-parse -q --verify "refs/tags/v{{version}}" >/dev/null; then
        git tag -a "v{{version}}" -m "Fraypad v{{version}}"
    fi
    git push origin main "v{{version}}"

    # 5. Create GitHub release (idempotent)
    if gh release view "v{{version}}" >/dev/null 2>&1; then
        echo "==> GitHub release v{{version}} already exists, skipping"
    else
        notes_arg="{{notes_file}}"
        if [[ -z "$notes_arg" ]]; then
            notes_tmp="$(mktemp /tmp/fraypad-release-notes.XXXXXX.md)"
            trap 'rm -f "$notes_tmp"' EXIT
            prev_tag="$(git describe --tags --abbrev=0 "v{{version}}^" 2>/dev/null || git describe --tags --abbrev=0 2>/dev/null || true)"
            {
                echo "## What's New in v{{version}}"
                echo ""
                echo "### Section"
                echo "- **Title:** Description"
                echo ""
                echo "<!-- Write release notes above. Lines starting with '<!--' are stripped. -->"
                if [[ -n "$prev_tag" ]]; then
                    echo "<!-- Commits since $prev_tag: -->"
                    git log --oneline "$prev_tag..HEAD" | sed 's/^/<!--   /; s/$/ -->/'
                fi
            } > "$notes_tmp"
            "${EDITOR:-vi}" "$notes_tmp"
            sed -i '/^<!--/d' "$notes_tmp"
            if [[ -z "$(tr -d '[:space:]' < "$notes_tmp")" ]]; then
                echo "error: empty release notes, aborting GitHub release" >&2
                exit 1
            fi
            notes_arg="$notes_tmp"
        fi
        gh release create "v{{version}}" \
            "dist/fraypad-linux-x86_64.tar.gz" \
            "dist/fraypad-android.apk" \
            --title "Fraypad v{{version}}" \
            --notes-file "$notes_arg"
    fi
