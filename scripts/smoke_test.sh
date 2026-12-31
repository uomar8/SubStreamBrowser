#!/usr/bin/env bash
# AI-NOTE: Runs the instrumented smoke test (every tab opens, no crash) on a connected device/emulator.
# Needs `adb devices` to list a device. The cloud VM has no KVM, so run this on a phone (USB/wireless adb) or a KVM host.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
if ! "$ANDROID_HOME/platform-tools/adb" devices | awk 'NR>1 && $2=="device"' | grep -q .; then
  echo "SKIP: no device/emulator connected (adb devices is empty)"; exit 0
fi
./gradlew connectedDebugAndroidTest --console=plain
