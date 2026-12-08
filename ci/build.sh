#!/usr/bin/env bash
# GitHub Actions 러너에서 CircleLens APK를 빌드한다.
# BUILD_TYPE=release(기본): 릴리스 키스토어로 서명한 APK
# BUILD_TYPE=debug: 디버그 키로 서명한 APK
set -euo pipefail

BUILD_TYPE="${BUILD_TYPE:-release}"
STORE_PATH=""
cleanup() {
  if [ -n "$STORE_PATH" ] && [ -f "$STORE_PATH" ]; then
    rm -f "$STORE_PATH"
  fi
}
trap cleanup EXIT

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
echo "Android SDK root: $SDK_ROOT"
echo "Build type: $BUILD_TYPE"

SDKM=$(ls -d "$SDK_ROOT"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | head -1 || true)
if [ -n "$SDKM" ]; then
  echo "sdkmanager: $SDKM"
  yes | "$SDKM" --licenses > /dev/null 2>&1 || true
  yes | "$SDKM" 'platforms;android-35' 'build-tools;35.0.0' 'platform-tools' || true
else
  echo "sdkmanager not found under $SDK_ROOT" >&2
fi

echo "sdk.dir=$SDK_ROOT" > local.properties

if ! command -v gradle > /dev/null 2>&1; then
  echo "gradle not on PATH; downloading Gradle 8.9" >&2
  curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-8.9-bin.zip
  unzip -q /tmp/gradle.zip -d /opt
  export PATH="/opt/gradle-8.9/bin:$PATH"
fi
gradle --version

if [ "$BUILD_TYPE" = "release" ]; then
  if [ -z "${KEYSTORE_BASE64:-}" ]; then
    echo "KEYSTORE_BASE64 secret is not set; a release APK must be signed with the release keystore." >&2
    exit 1
  fi
  STORE_PATH="$(mktemp "${TMPDIR:-/tmp}/circlelens-release-XXXXXX.jks")"
  umask 077
  printf '%s' "$KEYSTORE_BASE64" | tr -d '\n\r' | base64 -d > "$STORE_PATH"
  export CIRCLELENS_STORE_FILE="$STORE_PATH"
  export CIRCLELENS_STORE_PASSWORD="${KEYSTORE_PASSWORD:-}"
  export CIRCLELENS_KEY_ALIAS="${KEY_ALIAS:-circlelens}"
  export CIRCLELENS_KEY_PASSWORD="${KEY_PASSWORD:-}"

  gradle assembleRelease --no-daemon --stacktrace

  APK=app/build/outputs/apk/release/app-release.apk
  APKSIGNER=$(ls -d "$SDK_ROOT"/build-tools/*/apksigner 2>/dev/null | tail -1 || true)
  if [ -n "$APKSIGNER" ]; then
    echo "--- APK signer certificate ---"
    "$APKSIGNER" verify --print-certs "$APK" | sed -n '1,12p'
  fi
else
  gradle assembleDebug --no-daemon --stacktrace
  APK=app/build/outputs/apk/debug/app-debug.apk
fi

ls -l "$APK"
