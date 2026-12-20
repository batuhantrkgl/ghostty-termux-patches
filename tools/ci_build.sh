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

if [[ "${BUILD_LIBGHOSTTY_VT:-0}" == "1" ]]; then
  echo "==> Building libghostty-vt from source (Zig + NDK)"
  bash /workspace/tools/build_libghostty_vt_ci.sh
fi

echo "==> Compiling native C dpkg-ghostty relocator"
NDK_BIN="${ANDROID_HOME:-/opt/android-sdk-linux}/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ -f app/src/main/cpp/dpkg_ghostty.c && -x "${NDK_BIN}/aarch64-linux-android24-clang" ]]; then
  VT_ROOT="terminal-emulator/src/main/cpp/third_party/ghostty-vt"
  compile_dpkg_abi() {
    local abi="$1" cc="$2" arch="$3"
    if [[ -d "${VT_ROOT}/${abi}" && -x "${NDK_BIN}/${cc}" ]]; then
      mkdir -p "app/src/main/jniLibs/${abi}"
      "${NDK_BIN}/${cc}" -O2 -Wall -Wextra -fPIE -pie \
        -DARCH_NAME="\"${arch}\"" \
        app/src/main/cpp/dpkg_ghostty.c \
        -o "app/src/main/jniLibs/${abi}/libdpkg-ghostty.so"
    fi
  }
  compile_dpkg_abi "arm64-v8a"   "aarch64-linux-android24-clang"  "aarch64"
  compile_dpkg_abi "armeabi-v7a" "armv7a-linux-androideabi24-clang" "arm"
  compile_dpkg_abi "x86"         "i686-linux-android24-clang"     "i686"
  compile_dpkg_abi "x86_64"      "x86_64-linux-android24-clang"   "x86_64"
  ls -lh app/src/main/jniLibs/*/libdpkg-ghostty.so
fi

if [[ -f /workspace/tools/test_dpkg_ghostty.sh ]]; then
  echo "==> Running native C dpkg-ghostty end-to-end test suite"
  bash /workspace/tools/test_dpkg_ghostty.sh
fi

echo "==> Running unit tests (:terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest)"
chmod +x ./gradlew
./gradlew "${GRADLE_ARGS[@]}" :terminal-emulator:testDebugUnitTest :terminal-view:testDebugUnitTest :app:testDebugUnitTest

if [[ "${RELEASE_BUILD:-0}" == "1" ]]; then
  echo "==> Building split per-ABI release APKs (:app:assembleRelease)"
  if [[ -n "${RELEASE_TAG:-${BUILDKITE_TAG:-}}" ]]; then
    GRADLE_ARGS+=("-PghosttyReleaseTag=${RELEASE_TAG:-${BUILDKITE_TAG:-}}")
  fi
  export TERMUX_SPLIT_APKS_FOR_RELEASE_BUILDS=1
  ./gradlew "${GRADLE_ARGS[@]}" :app:assembleRelease
  ls -lh app/build/outputs/apk/release/*.apk
else
  echo "==> Building debug APKs (:app:assembleDebug)"
  ./gradlew "${GRADLE_ARGS[@]}" :app:assembleDebug
  ls -lh app/build/outputs/apk/debug/*.apk
fi
