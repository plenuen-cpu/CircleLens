#!/usr/bin/env bash
# GitHub Actions 러너에서 CircleLens 디버그 APK를 빌드한다.
set -euo pipefail

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
echo "Android SDK root: $SDK_ROOT"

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
gradle assembleDebug --no-daemon --stacktrace

APK=app/build/outputs/apk/debug/app-debug.apk
ls -l "$APK"
