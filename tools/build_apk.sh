#!/usr/bin/env bash
# Build Skydive Android APK(s) and copy them into dist/ with SHA-256 checksums.
# Usage:
#   tools/build_apk.sh              # debug APK only
#   tools/build_apk.sh --release    # debug + release APK (requires signing env vars)
#
# Release signing environment variables (placeholder contract, finalized later):
#   ANDROID_KEYSTORE_FILE      path to the keystore (.jks/.keystore)
#   ANDROID_KEYSTORE_PASSWORD  keystore password
#   ANDROID_KEY_ALIAS          key alias
#   ANDROID_KEY_PASSWORD        key password
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

BUILD_RELEASE=0
for arg in "$@"; do
  case "$arg" in
    --release)
      BUILD_RELEASE=1
      ;;
    -h|--help)
      awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"
      exit 0
      ;;
    *)
      echo "Unknown argument: $arg" >&2
      echo "Usage: tools/build_apk.sh [--release]" >&2
      exit 2
      ;;
  esac
done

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

if [[ "$BUILD_RELEASE" -eq 1 ]]; then
  MISSING=()
  for var in ANDROID_KEYSTORE_FILE ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS ANDROID_KEY_PASSWORD; do
    if [[ -z "${!var:-}" ]]; then
      MISSING+=("$var")
    fi
  done
  if [[ ${#MISSING[@]} -gt 0 ]]; then
    echo "ERROR: --release requires signing environment variables:" >&2
    printf '  - %s\n' "${MISSING[@]}" >&2
    echo "See docs/BUILD.md (Release signing)." >&2
    exit 1
  fi
  if [[ ! -f "${ANDROID_KEYSTORE_FILE}" ]]; then
    echo "ERROR: ANDROID_KEYSTORE_FILE does not exist: ${ANDROID_KEYSTORE_FILE}" >&2
    exit 1
  fi
fi

mkdir -p dist

gradle_tasks=(":app:assembleDebug")
if [[ "$BUILD_RELEASE" -eq 1 ]]; then
  gradle_tasks+=(":app:assembleRelease")
fi

echo "==> Running: ./gradlew ${gradle_tasks[*]} --stacktrace"
./gradlew "${gradle_tasks[@]}" --stacktrace

DEBUG_APK="app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$DEBUG_APK" ]]; then
  echo "ERROR: debug APK not found at $DEBUG_APK" >&2
  exit 1
fi

cp -f "$DEBUG_APK" "dist/skydive-android-debug.apk"
(
  cd dist
  sha256sum "skydive-android-debug.apk" > "skydive-android-debug.apk.sha256"
)
echo "==> dist/skydive-android-debug.apk ($(du -h dist/skydive-android-debug.apk | awk '{print $1}'))"
cat "dist/skydive-android-debug.apk.sha256"

if [[ "$BUILD_RELEASE" -eq 1 ]]; then
  RELEASE_APK=""
  for candidate in \
    "app/build/outputs/apk/release/app-release.apk" \
    "app/build/outputs/apk/release/app-release-unsigned.apk"; do
    if [[ -f "$candidate" ]]; then
      RELEASE_APK="$candidate"
      break
    fi
  done
  if [[ -z "$RELEASE_APK" ]]; then
    echo "ERROR: release APK not found under app/build/outputs/apk/release/" >&2
    exit 1
  fi
  if [[ "$RELEASE_APK" == *unsigned* ]]; then
    echo "WARNING: release APK is unsigned (release signing is not wired in app/build.gradle.kts yet)."
  fi
  cp -f "$RELEASE_APK" "dist/skydive-android-release.apk"
  (
    cd dist
    sha256sum "skydive-android-release.apk" > "skydive-android-release.apk.sha256"
  )
  echo "==> dist/skydive-android-release.apk ($(du -h dist/skydive-android-release.apk | awk '{print $1}'))"
  cat "dist/skydive-android-release.apk.sha256"
fi
