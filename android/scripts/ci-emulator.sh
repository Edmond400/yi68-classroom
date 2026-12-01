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
avd_home="$avd_root/.android/avd"
mkdir -p "$avd_home"
# Keep the isolated AVD location scoped to the emulation tools. Overriding
# ANDROID_USER_HOME for Gradle would create a different debug keystore.
with_avd() {
  env ANDROID_SDK_HOME="$avd_root" ANDROID_USER_HOME="$avd_root/.android" \
    ANDROID_EMULATOR_HOME="$avd_root/.android" ANDROID_AVD_HOME="$avd_home" "$@"
}
"$cli/sdkmanager" --sdk_root="$sdk" 'emulator' "$image"
avd_name=yi68_android35
with_avd "$cli/avdmanager" create avd --name "$avd_name" --package "$image" \
  --path "$avd_home/$avd_name.avd" --device pixel --force
with_avd "$sdk/emulator/emulator" -list-avds | grep -Fx "$avd_name"
with_avd "$sdk/emulator/emulator" -avd yi68_android35 -no-window -no-audio -no-boot-anim \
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
version="$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1)"
candidate="dist/yi68-v$version-debug.apk"
base_code="$("$sdk/build-tools/36.0.0/aapt" dump badging "$candidate" | sed -nE "s/^package:.*versionCode='([0-9]+)'.*/\1/p")"
test -n "$base_code"
upgrade_code="$((base_code+1))"
"$adb" install "$candidate"
./gradlew --no-daemon assembleDebugAndroidTest
"$adb" shell dumpsys package cn.thuart68.app.debug | grep "versionCode=$base_code "
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
signer="$sdk/build-tools/36.0.0/apksigner"
certificate() { "$signer" verify --print-certs "$1" | grep 'Signer #1 certificate SHA-256 digest'; }
test "$(certificate "$candidate")" = "$(certificate "$test_apk")"
"$adb" install -r "$test_apk"
runner=cn.thuart68.app.debug.test/androidx.test.runner.AndroidJUnitRunner
failed=0
fixture() {
  local name="$1" log="$2"
  if ! "$adb" shell am instrument -w -e class "cn.thuart68.app.DeviceSmokeTest#$name" "$runner" | tee "$log"; then
    failed=1
  fi
  if ! grep -q 'OK (1 test)' "$log"; then failed=1; fi
}
fixture independentZipSave device-smoke.log
fixture originalImageSave device-original.log
fixture blobSystemSave device-blob.log
fixture retryAfterHttpFailure device-retry.log
storage_check() {
  "$adb" shell am instrument -w \
    -e class 'cn.thuart68.app.DeviceSmokeTest#isolatedStorageAcrossInstall' \
    -e yi68Stage "$1" "$runner" \
    | tee "storage-$1.log"
  grep -q 'OK (1 test)' "storage-$1.log"
}
storage_check record
./gradlew --no-daemon -Pyi68TestVersionCode="$upgrade_code" assembleDebug
test "$(certificate "$candidate")" = "$(certificate app/build/outputs/apk/debug/app-debug.apk)"
"$adb" install -r app/build/outputs/apk/debug/app-debug.apk
"$adb" shell dumpsys package cn.thuart68.app.debug | grep "versionCode=$upgrade_code "
storage_check check
test "$failed" = 0
