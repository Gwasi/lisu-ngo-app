#!/usr/bin/env bash
# Drive the local emulator: boot it, install the app, run the device self-test, read the report.
#
# The self-test runs inside the app, not as an instrumentation run, because the thing worth
# checking is the shipped app: the model graphs that actually got packaged, the themes a user
# switches between, the API call the phone really makes. An instrumentation test runs against a
# different classpath and a stub model and would pass even when the APK is wrong.
#
# The app writes its report to its own files directory and prints a marker line to logcat, so the
# result can be read without a rooted device or a debugger attached.
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
AVD="${LISU_AVD:-lisu_api35}"
PACKAGE="${LISU_PACKAGE:-dev.siga.lisuapp.debug}"
REPORT_MARKER="LISU_SELFTEST_DONE"

running() { adb get-state >/dev/null 2>&1 && [ "$(adb get-state)" = "device" ]; }

start() {
  if running; then echo "emulator already running"; return 0; fi
  nohup emulator -avd "$AVD" -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect \
    > /tmp/lisu-emulator.log 2>&1 &
  echo "booting $AVD"
  for _ in $(seq 1 120); do
    if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
      echo "booted"
      return 0
    fi
    sleep 2
  done
  echo "the emulator did not boot within 4 minutes; /tmp/lisu-emulator.log has the reason" >&2
  return 1
}

stop() {
  adb emu kill 2>/dev/null || true
  echo "emulator shutdown requested"
}

install() {
  local apk="$1"
  [ -f "$apk" ] || { echo "no APK at $apk" >&2; return 1; }
  adb install -r -g "$apk"
}

selftest() {
  adb logcat -c || true
  # `--ez selftest` asks the app to run its suite at launch instead of opening the normal screen.
  adb shell am start -n "$PACKAGE/dev.siga.lisuapp.MainActivity" --ez selftest true >/dev/null
  for _ in $(seq 1 300); do
    if adb logcat -d -s LisuSelfTest 2>/dev/null | grep -q "$REPORT_MARKER"; then
      local report
      report="$(adb shell run-as "$PACKAGE" cat /data/data/"$PACKAGE"/files/selftest.json 2>/dev/null | tr -d '\r')"
      if [ -n "$report" ]; then
        printf '%s\n' "$report"
        # A report that says failed is a real failure, and the caller needs that as an exit code,
        # not as a string to squint at.
        if printf '%s' "$report" | grep -q '"ok": true'; then return 0; fi
        return 1
      fi
      adb logcat -d -s LisuSelfTest | tail -40
      return 1
    fi
    sleep 2
  done
  echo "no self-test report within 10 minutes" >&2
  adb logcat -d -s LisuSelfTest | tail -40
  return 1
}

case "${1:-}" in
  start) start ;;
  stop) stop ;;
  install) install "${2:?pass an APK path}" ;;
  selftest) selftest ;;
  *) echo "usage: $0 {start|stop|install <apk>|selftest}" >&2; exit 2 ;;
esac
