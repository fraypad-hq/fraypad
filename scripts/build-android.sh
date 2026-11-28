#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT/kmp"
./gradlew :composeApp:assembleRelease
echo "APK: $REPO_ROOT/kmp/composeApp/build/outputs/apk/release/composeApp-release.apk"
