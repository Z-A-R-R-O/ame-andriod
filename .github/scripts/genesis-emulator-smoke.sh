#!/usr/bin/env bash
set -euo pipefail

api_level="$1"
diagnostics="../../genesis-emulator-api${api_level}"
mkdir -p "$diagnostics"
capture_diagnostics() {
  timeout 20s adb logcat -d -t 1500 > "$diagnostics/logcat.txt" 2>&1 || true
  timeout 10s adb shell dumpsys activity activities > "$diagnostics/activities.txt" 2>&1 || true
  timeout 10s adb shell getprop > "$diagnostics/device-properties.txt" 2>&1 || true
}
trap capture_diagnostics EXIT

wait_for_foreground_ready() {
  local deadline=$((SECONDS + 120))
  local boot_done=""
  local dev_done=""
  local focus=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    boot_done="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
    dev_done="$(adb shell getprop dev.bootcomplete 2>/dev/null | tr -d '\r' || true)"
    if [ "$boot_done" = "1" ] && { [ -z "$dev_done" ] || [ "$dev_done" = "1" ]; }; then
      break
    fi
    sleep 3
  done
  [ "$boot_done" = "1" ] || { echo "Emulator sys.boot_completed did not reach 1" >&2; return 1; }

  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
  adb shell input keyevent 82 >/dev/null 2>&1 || true
  adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true
  adb shell settings put global transition_animation_scale 0 >/dev/null 2>&1 || true
  adb shell settings put global animator_duration_scale 0 >/dev/null 2>&1 || true

  local focus_deadline=$((SECONDS + 90))
  while [ "$SECONDS" -lt "$focus_deadline" ]; do
    focus="$(adb shell dumpsys window 2>/dev/null | grep -m1 'mCurrentFocus=' | tr -d '\r' || true)"
    case "$focus" in
      *"Application Not Responding: com.opendroid.aiagent"*)
        echo "Target app ANR detected: $focus" >&2
        return 1
        ;;
      *"Application Not Responding"*)
        echo "Dismissing system ANR dialog: $focus" >&2
        adb shell input keyevent 4 >/dev/null 2>&1 || true
        adb shell input keyevent 3 >/dev/null 2>&1 || true
        ;;
      *"mCurrentFocus=Window{"*)
        if [[ "$focus" != *"StatusBar"* && "$focus" != *"Keyguard"* && "$focus" != *"NotificationShade"* && "$focus" != *"null"* ]]; then
          printf '%s\n' "$focus" > "$diagnostics/foreground-ready.txt"
          return 0
        fi
        ;;
    esac
    sleep 3
  done
  echo "Emulator foreground window not ready; last mCurrentFocus=$focus" >&2
  return 1
}

wait_for_app_alive() {
  local pkg="$1"
  local deadline=$((SECONDS + 20))
  local pid=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    pid="$(adb shell pidof "$pkg" 2>/dev/null | tr -d '\r' || true)"
    if [ -n "$pid" ]; then
      sleep 3
      pid="$(adb shell pidof "$pkg" 2>/dev/null | tr -d '\r' || true)"
      if [ -n "$pid" ]; then
        printf '%s\n' "$pid"
        return 0
      fi
    fi
    sleep 1
  done
  echo "Process $pkg failed to stay alive after launch" >&2
  return 1
}

test -s app/build/outputs/apk/debug/app-debug.apk
(free -h > "$diagnostics/memory-before.txt" 2>/dev/null || true)
df -h . > "$diagnostics/storage-before.txt"
wait_for_foreground_ready
timeout 30s adb install -r app/build/outputs/apk/debug/app-debug.apk
timeout 20s adb shell pm path com.opendroid.aiagent
timeout 30s adb shell monkey -p com.opendroid.aiagent -c android.intent.category.LAUNCHER 1
wait_for_app_alive com.opendroid.aiagent
wait_for_foreground_ready
timeout 30m ./gradlew :app:connectedDebugAndroidTest --max-workers=2 ${GRADLE_EXTRA_ARGS:+"$GRADLE_EXTRA_ARGS"} --stacktrace
