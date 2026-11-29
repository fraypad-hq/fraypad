#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if compgen -G "$HOME/.sdkman/candidates/java/21*" >/dev/null; then
    active_java="${JAVA_HOME:+$JAVA_HOME/bin/}java"
    if ! "$active_java" -version 2>&1 | grep -q 'version "21\.'; then
        export JAVA_HOME="$(compgen -G "$HOME/.sdkman/candidates/java/21*" | head -n 1)"
    fi
fi
cd "$REPO_ROOT/kmp"
./gradlew :composeApp:assembleRelease
echo "APK: $REPO_ROOT/kmp/composeApp/build/outputs/apk/release/composeApp-release.apk"
