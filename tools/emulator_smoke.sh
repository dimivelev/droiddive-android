#!/usr/bin/env bash
# Emulator smoke test for CI (runs inside reactivecircus/android-emulator-runner).
# Launches the debug APK, dismisses a system launcher ANR dialog if the slow software
# emulator raises one, captures evidence, then grants adb-grantable permissions and relaunches
# to verify the onboarding checklist updates.
set -euo pipefail

PACKAGE="dev.droiddive.android.debug"
ACTIVITY="$PACKAGE/dev.droiddive.android.MainActivity"

echo "==> Installing APK"
adb install -r app/build/outputs/apk/debug/app-debug.apk

echo "==> Cold launch"
adb shell am start -W -n "$ACTIVITY"
sleep 7
echo "PID: $(adb shell pidof "$PACKAGE" || true)"

dismiss_anr() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
  local coords
  coords="$(python3 - <<'PY' 2>/dev/null || true
import re
try:
    xml = open('/tmp/ui.xml').read()
    m = re.search(r'text="Wait"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
except Exception:
    pass
PY
)"
  if [ -n "$coords" ]; then
    echo "Dismissing system ANR dialog at: $coords"
    # shellcheck disable=SC2086
    adb shell input tap $coords || true
    sleep 2
  fi
}

dump_and_capture() {
  local prefix="$1"
  dismiss_anr
  adb shell uiautomator dump "/sdcard/${prefix}.xml" >/dev/null 2>&1 || true
  adb pull "/sdcard/${prefix}.xml" "${prefix}-window.xml" >/dev/null 2>&1 || true
  adb exec-out screencap -p > "emulator-${prefix}.png" || true
}

dump_and_capture "home"

echo "==> Granting adb-grantable permissions"
adb shell pm grant "$PACKAGE" android.permission.RECORD_AUDIO || true
adb shell pm grant "$PACKAGE" android.permission.POST_NOTIFICATIONS || true
adb shell appops set "$PACKAGE" SYSTEM_ALERT_WINDOW allow || true
adb shell settings put secure enabled_accessibility_services \
  "$PACKAGE/dev.droiddive.android.control.AgentAccessibilityService" || true
adb shell settings put secure accessibility_enabled 1 || true
sleep 2

echo "==> Relaunch with permissions granted"
adb shell am force-stop "$PACKAGE"
adb shell am start -W -n "$ACTIVITY"
sleep 7
dump_and_capture "ready"

adb logcat -d -t 1000 > emulator-logcat.txt || true
echo "==> Resumed activity:"
adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -3 || true
echo "==> Final PID: $(adb shell pidof "$PACKAGE" || true)"
echo "==> Emulator script complete"
