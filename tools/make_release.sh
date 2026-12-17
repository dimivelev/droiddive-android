#!/usr/bin/env bash
# Package the built debug APK into dist/ for the v0.1.0-alpha.1 preview release.
#
# Usage:
#   tools/make_release.sh [--verify | --no-verify]
#
# Outputs (overwritten idempotently; identical bytes -> identical checksums):
#   dist/skydive-android-0.1.0-alpha.1-debug.apk
#   dist/skydive-android-debug.apk
#   dist/SHA256SUMS
#
# By default the source APK is verified with apksigner when it can be found in
# $ANDROID_HOME/build-tools/37.0.0 (or on PATH). --verify requires apksigner and
# fails if it is missing; --no-verify skips signature verification.
#
# Environment overrides (optional):
#   APK_SOURCE       default: app/build/outputs/apk/debug/app-debug.apk
#   DIST_DIR         default: dist
#   RELEASE_VERSION  default: 0.1.0-alpha.1
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

RELEASE_VERSION="${RELEASE_VERSION:-0.1.0-alpha.1}"
APK_SOURCE="${APK_SOURCE:-app/build/outputs/apk/debug/app-debug.apk}"
DIST_DIR="${DIST_DIR:-dist}"
VERSIONED_NAME="skydive-android-${RELEASE_VERSION}-debug.apk"
GENERIC_NAME="skydive-android-debug.apk"
SUMS_NAME="SHA256SUMS"
BUILD_TOOLS_VERSION="37.0.0"

VERIFY_MODE="auto" # auto | require | skip

usage() {
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "$0"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --verify)
      VERIFY_MODE="require"
      shift
      ;;
    --no-verify|--skip-verify)
      VERIFY_MODE="skip"
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

# Match the sandbox defaults used by tools/verify.sh and tools/build_apk.sh.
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

if [[ ! -f "$APK_SOURCE" ]]; then
  echo "ERROR: debug APK not found at $APK_SOURCE" >&2
  echo "Build it first: ./gradlew :app:assembleDebug" >&2
  exit 1
fi
if [[ ! -s "$APK_SOURCE" ]]; then
  echo "ERROR: debug APK is empty: $APK_SOURCE" >&2
  exit 1
fi

find_apksigner() {
  local candidate
  for candidate in \
    "${ANDROID_HOME:-}/build-tools/$BUILD_TOOLS_VERSION/apksigner" \
    "${ANDROID_SDK_ROOT:-}/build-tools/$BUILD_TOOLS_VERSION/apksigner" \
    "/opt/android-sdk/build-tools/$BUILD_TOOLS_VERSION/apksigner"; do
    if [[ -n "$candidate" && -x "$candidate" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  if command -v apksigner >/dev/null 2>&1; then
    command -v apksigner
    return 0
  fi
  return 1
}

if [[ "$VERIFY_MODE" != "skip" ]]; then
  if APKSIGNER="$(find_apksigner)"; then
    echo "==> Verifying APK signature ($APKSIGNER)"
    "$APKSIGNER" verify --verbose --print-certs "$APK_SOURCE"
  elif [[ "$VERIFY_MODE" == "require" ]]; then
    echo "ERROR: apksigner not found (looked in ANDROID_HOME/build-tools/$BUILD_TOOLS_VERSION and PATH)" >&2
    exit 1
  else
    echo "WARNING: apksigner not found; skipping signature verification." >&2
  fi
fi

mkdir -p "$DIST_DIR"

TMP_VERSIONED="$(mktemp "$DIST_DIR/.${VERSIONED_NAME}.tmp.XXXXXX")"
TMP_GENERIC="$(mktemp "$DIST_DIR/.${GENERIC_NAME}.tmp.XXXXXX")"
TMP_SUMS="$(mktemp "$DIST_DIR/.${SUMS_NAME}.tmp.XXXXXX")"
TMP_SUMS_BASE="$(basename "$TMP_SUMS")"

cleanup() {
  rm -f -- "$TMP_VERSIONED" "$TMP_GENERIC" "$TMP_SUMS"
}
trap cleanup EXIT

cp -f -- "$APK_SOURCE" "$TMP_VERSIONED"
cp -f -- "$APK_SOURCE" "$TMP_GENERIC"
chmod 0644 -- "$TMP_VERSIONED" "$TMP_GENERIC"
mv -f -- "$TMP_VERSIONED" "$DIST_DIR/$VERSIONED_NAME"
mv -f -- "$TMP_GENERIC" "$DIST_DIR/$GENERIC_NAME"

(
  cd "$DIST_DIR"
  LC_ALL=C sha256sum "$VERSIONED_NAME" "$GENERIC_NAME" > "$TMP_SUMS_BASE"
)
chmod 0644 -- "$TMP_SUMS"
mv -f -- "$TMP_SUMS" "$DIST_DIR/$SUMS_NAME"

(
  cd "$DIST_DIR"
  sha256sum -c "$SUMS_NAME"
)

SOURCE_SHA="$(sha256sum "$APK_SOURCE" | awk '{print $1}')"
SOURCE_SIZE="$(stat -c '%s' "$APK_SOURCE")"
echo "==> Source: $APK_SOURCE ($SOURCE_SIZE bytes, sha256 $SOURCE_SHA)"
echo "==> Wrote $DIST_DIR/$VERSIONED_NAME"
echo "==> Wrote $DIST_DIR/$GENERIC_NAME"
echo "==> Wrote $DIST_DIR/$SUMS_NAME"
cat "$DIST_DIR/$SUMS_NAME"
