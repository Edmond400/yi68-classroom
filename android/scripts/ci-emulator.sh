#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
test -n "$sdk" && test -e /dev/kvm || { echo "No accelerated Android emulator on this runner." >&2; exit 1; }
if ! test -w /dev/kvm; then sudo chown "$(id -u)" /dev/kvm; fi
cli=""
for path in "$sdk/cmdline-tools/latest/bin" "$sdk"/cmdline-tools/*/bin; do
  if test -x "$path/sdkmanager"; then cli="$path"; break; fi
done
test -n "$cli" || { echo "sdkmanager is not installed." >&2; exit 1; }
image='system-images;android-35;google_apis;x86_64'
avd_root="$(mktemp -d "${RUNNER_TEMP:-/tmp}/yi68-android.XXXXXX")"
export ANDROID_SDK_HOME="$avd_root"
export ANDROID_USER_HOME="$avd_root/.android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
"$cli/sdkmanager" --sdk_root="$sdk" 'emulator' "$image"
avd_name=yi68_android35
"$cli/avdmanager" create avd --name "$avd_name" --package "$image" \
  --path "$ANDROID_AVD_HOME/$avd_name.avd" --device pixel --force
"$sdk/emulator/emulator" -list-avds | rg -Fx "$avd_name"
"$sdk/emulator/emulator" -avd yi68_android35 -no-window -no-audio -no-boot-anim \
  -no-snapshot -gpu swiftshader -camera-back none -camera-front none &
emulator_pid=$!
adb="$sdk/platform-tools/adb"
trap '"$adb" emu kill >/dev/null 2>&1 || true' EXIT
for ((i=0; i<85; i++)); do
  kill -0 "$emulator_pid" 2>/dev/null || { echo "The emulator exited before boot." >&2; exit 1; }
  boot="$(timeout 5 "$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if test "$boot" = 1; then break; fi
  sleep 2
done
test "$boot" = 1
"$adb" shell input keyevent 82
"$adb" shell settings put global window_animation_scale 0
"$adb" shell settings put global transition_animation_scale 0
"$adb" shell settings put global animator_duration_scale 0
"$adb" shell getprop ro.build.version.release
"$adb" shell dumpsys webviewupdate | sed -n '1,9p'
"$adb" install dist/yi68-v1.0.0-debug.apk
./gradlew --no-daemon connectedDebugAndroidTest
"$adb" shell dumpsys package cn.thuart68.app.debug | rg -m 1 'versionCode=1'
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$adb" install -r "$test_apk"
storage_check() {
  "$adb" shell am instrument -w \
    -e class 'cn.thuart68.app.DeviceSmokeTest#isolatedStorageAcrossInstall' \
    -e yi68Stage "$1" cn.thuart68.app.debug.test/androidx.test.runner.AndroidJUnitRunner \
    | tee "storage-$1.log"
  rg -q 'OK \(1 test\)' "storage-$1.log"
}
storage_check record
./gradlew --no-daemon -Pyi68TestVersionCode=2 assembleDebug
"$adb" install -r app/build/outputs/apk/debug/app-debug.apk
"$adb" shell dumpsys package cn.thuart68.app.debug | rg -m 1 'versionCode=2'
storage_check check
