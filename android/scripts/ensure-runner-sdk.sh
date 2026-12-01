#!/usr/bin/env bash
set -euo pipefail
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
printf 'Android SDK: %s\n' "$sdk"
if test -f "$sdk/platforms/android-36/android.jar" && test -x "$sdk/build-tools/36.0.0/apksigner"; then
  exit 0
fi
manager=""
for path in "$sdk/cmdline-tools/latest/bin/sdkmanager" "$sdk"/cmdline-tools/*/bin/sdkmanager; do
  if test -x "$path"; then manager="$path"; break; fi
done
test -n "$manager" || { echo "Android SDK and its command-line tools are missing on the runner." >&2; exit 1; }
"$manager" --sdk_root="$sdk" 'platforms;android-36' 'build-tools;36.0.0' 'platform-tools'
