#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIST_DIR="$REPO_ROOT/dist"
VERSION="$(sed -n 's/^version = "\(.*\)"/\1/p' "$REPO_ROOT/Cargo.toml" | head -n 1)"

mkdir -p "$DIST_DIR"

echo "==> Building Linux server (v$VERSION)"
if rustup target list --installed | grep -qx "x86_64-unknown-linux-musl"; then
    (cd "$REPO_ROOT" && cargo build --release --target x86_64-unknown-linux-musl -p fraypad)
    LINUX_BIN="$REPO_ROOT/target/x86_64-unknown-linux-musl/release/fraypad"
else
    (cd "$REPO_ROOT" && cargo build --release -p fraypad)
    LINUX_BIN="$REPO_ROOT/target/release/fraypad"
fi
cp "$LINUX_BIN" "$DIST_DIR/fraypad-linux-x86_64"
tar -C "$DIST_DIR" -czf "$DIST_DIR/fraypad-linux-x86_64.tar.gz" fraypad-linux-x86_64

echo "==> Building Android APK (v$VERSION)"
"$REPO_ROOT/scripts/build-android.sh"
cp "$REPO_ROOT/kmp/composeApp/build/outputs/apk/release/composeApp-release.apk" "$DIST_DIR/fraypad-android.apk"

echo "==> Release artifacts in $DIST_DIR:"
ls -lh "$DIST_DIR/fraypad-linux-x86_64" "$DIST_DIR/fraypad-linux-x86_64.tar.gz" "$DIST_DIR/fraypad-android.apk"
echo ""
echo "To create a GitHub Release:"
echo "  gh release create v$VERSION \"$DIST_DIR/fraypad-linux-x86_64.tar.gz\" \"$DIST_DIR/fraypad-android.apk\" --title \"Fraypad v$VERSION\" --generate-notes"
