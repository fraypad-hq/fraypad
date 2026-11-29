set shell := ["bash", "-euo", "pipefail", "-c"]

# List available recipes
default:
    @just --list

# Auto-detect JDK 21 from sdkman if active Java isn't 21
_java21 := '''
if compgen -G "$HOME/.sdkman/candidates/java/21*" >/dev/null; then
    active_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
    if ! "$active_java" -version 2>&1 | grep -q 'version "21\.'; then
        export JAVA_HOME="$(compgen -G "$HOME/.sdkman/candidates/java/21*" | head -n 1)"
    fi
fi
'''

# Format Rust code
fmt:
    cargo fmt --all

# Run Rust fmt check, clippy, docs, and tests
check-rust:
    cargo fmt --all --check
    cargo clippy --workspace --all-targets -- -D warnings
    RUSTDOCFLAGS="-D warnings" cargo doc --workspace --no-deps
    cargo test --workspace

# Run KMP desktop + Android unit tests
test-kmp:
    #!/usr/bin/env bash
    set -euo pipefail
    {{_java21}}
    ./kmp/gradlew -p kmp :composeApp:desktopTest :composeApp:testReleaseUnitTest

# Run all checks and tests (Rust + KMP)
check: check-rust test-kmp

# Build Android release APK
apk:
    #!/usr/bin/env bash
    set -euo pipefail
    {{_java21}}
    ./kmp/gradlew -p kmp :composeApp:assembleRelease
    echo "APK: kmp/composeApp/build/outputs/apk/release/composeApp-release.apk"

# Run the Compose Desktop client
desktop:
    #!/usr/bin/env bash
    set -euo pipefail
    {{_java21}}
    ./kmp/gradlew -p kmp :composeApp:run

# Regenerate README screenshots into assets/
screenshots:
    #!/usr/bin/env bash
    set -euo pipefail
    {{_java21}}
    ./kmp/gradlew -p kmp :composeApp:desktopTest -Dfraypad.generateScreenshots=true --tests com.fraypad.app.ScreenshotGeneratorTest --rerun-tasks

# Build Linux server + Android APK release artifacts into dist/
release: apk
    #!/usr/bin/env bash
    set -euo pipefail
    VERSION="$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -n 1)"
    mkdir -p dist
    echo "==> Building Linux server (v$VERSION)"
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
    echo ""
    echo "To create a GitHub Release:"
    echo "  gh release create v$VERSION \"dist/fraypad-linux-x86_64.tar.gz\" \"dist/fraypad-android.apk\" --title \"Fraypad v$VERSION\" --generate-notes"

# Check, build, commit, tag, push, and publish a GitHub release
publish: check release
    #!/usr/bin/env bash
    set -euo pipefail
    VERSION="$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -n 1)"
    git add -A
    git commit -m "Release v$VERSION"
    git tag -a "v$VERSION" -m "Fraypad v$VERSION"
    git push origin main "v$VERSION"
    gh release create "v$VERSION" \
        "dist/fraypad-linux-x86_64.tar.gz" \
        "dist/fraypad-android.apk" \
        --title "Fraypad v$VERSION" \
        --generate-notes
