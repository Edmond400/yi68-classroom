#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
command -v java >/dev/null || { echo "JDK 17 is required." >&2; exit 1; }
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
test -n "$sdk" && test -x "$sdk/build-tools/36.0.0/apksigner" && test -f "$sdk/platforms/android-36/android.jar" || {
  echo "Set ANDROID_SDK_ROOT and install platform android-36 / build-tools 36.0.0." >&2
  exit 1
}
mode="${1:-debug}"
version="$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1)"
case "$mode" in
  debug) tasks=(testDebugUnitTest lintDebug assembleDebug); variant=debug ;;
  release)
    for var in YI68_KEYSTORE YI68_STORE_PASSWORD YI68_KEY_ALIAS YI68_KEY_PASSWORD; do
      test -n "${!var:-}" || { echo "Missing signing variable: $var" >&2; exit 1; }
    done
    tasks=(testDebugUnitTest lintRelease assembleRelease); variant=release ;;
  *) echo "Usage: scripts/build-apk.sh debug|release" >&2; exit 2 ;;
esac
./gradlew --no-daemon "${tasks[@]}"
src="app/build/outputs/apk/$variant/app-$variant.apk"
mkdir -p dist
out="dist/yi68-v$version-$variant.apk"
install -m 0644 "$src" "$out"
"$sdk/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$out"
"$sdk/build-tools/36.0.0/aapt" dump badging "$out"
sha256sum "$out"
