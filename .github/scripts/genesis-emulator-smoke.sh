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

timeout 25m ./gradlew :app:assembleDebug --stacktrace
timeout 30s adb install -r app/build/outputs/apk/debug/app-debug.apk
timeout 20s adb shell pm path com.opendroid.aiagent
timeout 30s adb shell monkey -p com.opendroid.aiagent -c android.intent.category.LAUNCHER 1
sleep 10
timeout 15s adb shell pidof com.opendroid.aiagent
timeout 30m ./gradlew :app:connectedDebugAndroidTest --stacktrace
