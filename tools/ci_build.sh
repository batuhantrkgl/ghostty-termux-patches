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

echo "==> Compiling native C dpkg-ghostty relocator (arm64-v8a & x86_64)"
NDK_BIN="${ANDROID_HOME:-/opt/android-sdk-linux}/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ -f app/src/main/cpp/dpkg_ghostty.c && -x "${NDK_BIN}/aarch64-linux-android24-clang" ]]; then
  mkdir -p app/src/main/jniLibs/arm64-v8a app/src/main/jniLibs/x86_64
  "${NDK_BIN}/aarch64-linux-android24-clang" -O2 -Wall -Wextra -fPIE -pie \
    -DARCH_NAME='"aarch64"' \
    app/src/main/cpp/dpkg_ghostty.c \
    -o app/src/main/jniLibs/arm64-v8a/libdpkg-ghostty.so
  "${NDK_BIN}/x86_64-linux-android24-clang" -O2 -Wall -Wextra -fPIE -pie \
    -DARCH_NAME='"x86_64"' \
    app/src/main/cpp/dpkg_ghostty.c \
    -o app/src/main/jniLibs/x86_64/libdpkg-ghostty.so
  ls -lh app/src/main/jniLibs/*/libdpkg-ghostty.so
fi

echo "==> Running unit tests (:terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest)"
chmod +x ./gradlew
./gradlew "${GRADLE_ARGS[@]}" :terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest

if [[ "${RELEASE_BUILD:-0}" == "1" ]]; then
  echo "==> Building split per-ABI release APKs (:app:assembleRelease)"
  if [[ -n "${RELEASE_TAG:-${BUILDKITE_TAG:-}}" ]]; then
    GRADLE_ARGS+=("-PghosttyReleaseTag=${RELEASE_TAG:-${BUILDKITE_TAG:-}}")
  fi
  GRADLE_ARGS+=("-PsplitAPKsForReleaseBuilds=1")
  ./gradlew "${GRADLE_ARGS[@]}" :app:assembleRelease
  ls -lh app/build/outputs/apk/release/*.apk
else
  echo "==> Building debug APKs (:app:assembleDebug)"
  ./gradlew "${GRADLE_ARGS[@]}" :app:assembleDebug
  ls -lh app/build/outputs/apk/debug/*.apk
fi
