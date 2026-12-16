#!/usr/bin/env bash
set -euo pipefail

sdk="${ANDROID_HOME:?}/cmdline-tools/latest/bin"
image="system-images;android-35;google_apis;x86_64"
serial=emulator-5554
adb=("$ANDROID_HOME/platform-tools/adb" -s "$serial")
logs=build/device-tests
mkdir -p "$logs"

# This job runs on a disposable Linux runner. Keep the AVD and all adb
# operations confined to the emulator created here.
export ANDROID_AVD_HOME="${RUNNER_TEMP:?}/ci-avds"
mkdir -p "$ANDROID_AVD_HOME"
sudo chgrp "$(id -gn)" /dev/kvm
sudo chmod g+rw /dev/kvm
"$sdk/sdkmanager" --install emulator platform-tools "$image"
"$sdk/avdmanager" create avd --name ci35 --package "$image" --device pixel_5 <<<no
"$ANDROID_HOME/emulator/emulator" -avd ci35 -port 5554 -accel on -memory 3072 \
  -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader >"$logs/emulator.log" 2>&1 &
pid=$!
cleanup() {
  if kill -0 "$pid" 2>/dev/null; then
    timeout 15 "${adb[@]}" logcat -d -t 2000 >"$logs/logcat.txt" || true
    kill "$pid" || true
  fi
}
trap cleanup EXIT

deadline=$((SECONDS + 300))
until [[ $(timeout 10 "${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; do
  if ! kill -0 "$pid" 2>/dev/null || (( SECONDS >= deadline )); then
    tail -n 100 "$logs/emulator.log"
    exit 1
  fi
  sleep 2
done
"${adb[@]}" shell wm dismiss-keyguard
for setting in window_animation_scale transition_animation_scale animator_duration_scale; do
  "${adb[@]}" shell settings put global "$setting" 0
done

# Single-ABI injected builds are written to intermediates by AGP.
apk=app/build/intermediates/apk
"${adb[@]}" install -t "$apk/standard/debug/app-standard-x86_64-debug.apk"
"${adb[@]}" install -t "$apk/androidTest/standard/debug/app-standard-debug-androidTest.apk"
"${adb[@]}" shell appops set com.TusmugiSub.ci MANAGE_EXTERNAL_STORAGE allow
python3 tools/ci_device_tests.py --serial "$serial"
