#!/usr/bin/env bash
# Verify DroidDive (formerly DroidDive Android): unit tests, lint and debug APK build.
# Usage: tools/verify.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

if [[ -z "${JAVA_HOME:-}" && -d /usr/lib/jvm/java-21-openjdk-amd64 ]]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
fi
if [[ -n "${JAVA_HOME:-}" && -d "$JAVA_HOME/bin" ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if [[ -z "${ANDROID_HOME:-}" && -d /opt/android-sdk ]]; then
  export ANDROID_HOME=/opt/android-sdk
fi
if [[ -z "${ANDROID_SDK_ROOT:-}" && -n "${ANDROID_HOME:-}" ]]; then
  export ANDROID_SDK_ROOT="$ANDROID_HOME"
fi

echo "==> Repo root:     $REPO_ROOT"
echo "==> JAVA_HOME:     ${JAVA_HOME:-<unset>}"
echo "==> ANDROID_HOME:  ${ANDROID_HOME:-<unset>}"
echo "==> ANDROID_SDK_ROOT: ${ANDROID_SDK_ROOT:-<unset>}"

echo "==> Running :app:testDebugUnitTest :app:lintDebug :app:assembleDebug"
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --stacktrace

APK="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$APK" ]]; then
  echo "ERROR: debug APK not found at $APK" >&2
  exit 1
fi

echo "==> Debug APK: $APK"
echo "==> Size: $(du -h "$APK" | awk '{print $1}') ($(stat -c%s "$APK") bytes)"
echo "==> SHA-256:"
sha256sum "$APK"
