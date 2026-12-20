#!/usr/bin/env bash
set -euo pipefail

echo "==> Ensuring required Android SDK components (API 36, NDK 27.3.13750724, CMake 3.22.1)"
yes | sdkmanager --licenses >/dev/null 2>&1 || true
sdkmanager \
  "platforms;android-36" \
  "ndk;27.3.13750724" \
  "cmake;3.22.1" \
  "build-tools;35.0.0"

GRADLE_ARGS=(--no-daemon --stacktrace)
if [[ -n "${TERMUX_PACKAGE_NAME:-}" && "${TERMUX_PACKAGE_NAME}" != "com.termux" ]]; then
  GRADLE_ARGS+=("-PtermuxPackageName=${TERMUX_PACKAGE_NAME}")
fi

echo "==> Running unit tests (:terminal-emulator:testDebugUnitTest :app:testDebugUnitTest)"
chmod +x ./gradlew
./gradlew "${GRADLE_ARGS[@]}" :terminal-emulator:testDebugUnitTest :app:testDebugUnitTest

echo "==> Building debug APKs (:app:assembleDebug)"
./gradlew "${GRADLE_ARGS[@]}" :app:assembleDebug

echo "==> Build outputs:"
ls -lh app/build/outputs/apk/debug/*.apk
