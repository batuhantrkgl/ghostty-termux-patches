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

echo "==> Compiling native C dpkg-ghostty relocator & libghostty-compat.so LD_PRELOAD shim"
NDK_BIN="${ANDROID_HOME:-/opt/android-sdk-linux}/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ -x "${NDK_BIN}/aarch64-linux-android24-clang" ]]; then
  VT_ROOT="terminal-emulator/src/main/cpp/third_party/ghostty-vt"
  compile_native_abi() {
    local abi="$1" cc="$2" arch="$3"
    if [[ -d "${VT_ROOT}/${abi}" && -x "${NDK_BIN}/${cc}" ]]; then
      mkdir -p "app/src/main/jniLibs/${abi}"
      if [[ -f app/src/main/cpp/dpkg_ghostty.c ]]; then
        "${NDK_BIN}/${cc}" -O2 -Wall -Wextra -fPIE -pie \
          -Wl,-z,max-page-size=16384 \
          -DARCH_NAME="\"${arch}\"" \
          app/src/main/cpp/dpkg_ghostty.c \
          -o "app/src/main/jniLibs/${abi}/libdpkg-ghostty.so"
      fi
      if [[ -f app/src/main/cpp/ghostty_api.c ]]; then
        "${NDK_BIN}/${cc}" -O2 -Wall -Wextra -Werror -std=c11 -fPIE -pie \
          -Wl,-z,max-page-size=16384 \
          app/src/main/cpp/ghostty_api.c \
          -o "app/src/main/jniLibs/${abi}/libghostty-api.so"
      fi
      if [[ -f app/src/main/cpp/ghostty_compat.c ]]; then
        "${NDK_BIN}/${cc}" -O2 -Wall -Wextra -Werror -std=c11 -fPIC -shared \
          -D_GNU_SOURCE -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 -fno-builtin \
          -fvisibility=hidden \
          -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now -Wl,--no-undefined \
          -Wl,--exclude-libs,ALL \
          -Wl,-soname,libghostty-compat.so \
          app/src/main/cpp/ghostty_compat.c \
          -ldl \
          -o "app/src/main/jniLibs/${abi}/libghostty-compat.so"
      fi
    fi
  }
  compile_native_abi "arm64-v8a"   "aarch64-linux-android24-clang"   "aarch64"
  compile_native_abi "armeabi-v7a" "armv7a-linux-androideabi24-clang" "arm"
  compile_native_abi "x86"         "i686-linux-android24-clang"      "i686"
  compile_native_abi "x86_64"      "x86_64-linux-android24-clang"    "x86_64"
  ls -lh app/src/main/jniLibs/*/libdpkg-ghostty.so app/src/main/jniLibs/*/libghostty-api.so app/src/main/jniLibs/*/libghostty-compat.so 2>/dev/null || true

  if [[ -x "${NDK_BIN}/llvm-readelf" && -x "${NDK_BIN}/llvm-nm" ]]; then
    echo "==> Verifying ELF alignment, DT_NEEDED, and API-24 symbols"
    for so in app/src/main/jniLibs/*/libghostty-compat.so app/src/main/jniLibs/*/libdpkg-ghostty.so app/src/main/jniLibs/*/libghostty-api.so; do
      [[ -f "${so}" ]] || continue
      bad_align="$("${NDK_BIN}/llvm-readelf" -lW "${so}" | awk '/^ *LOAD /{if ($NF != "0x4000" && $NF != "0x10000") print $0}')"
      if [[ -n "${bad_align}" ]]; then
        echo "FAIL: ${so} has LOAD segment without 16KB alignment:" >&2
        echo "${bad_align}" >&2
        exit 1
      fi
      echo "  [OK] 16KB LOAD alignment: ${so}"
      if [[ "${so}" == */libghostty-compat.so ]]; then
        needed="$("${NDK_BIN}/llvm-readelf" -d "${so}" | awk '/NEEDED/{print $NF}' | tr -d '[]')"
        for lib in ${needed}; do
          if [[ "${lib}" != "libc.so" && "${lib}" != "libdl.so" ]]; then
            echo "FAIL: ${so} has forbidden DT_NEEDED: ${lib}" >&2
            exit 1
          fi
        done
        echo "  [OK] DT_NEEDED (${needed//$'\n'/ }): ${so}"
        leaked_rt="$("${NDK_BIN}/llvm-nm" -D --defined-only "${so}" | awk '$3 ~ /^(__emutls|__aarch64|__aeabi|__clang|__clear_cache)/{print $0}' || true)"
        if [[ -n "${leaked_rt}" ]]; then
          echo "FAIL: ${so} leaks compiler-rt/emutls symbols into .dynsym:" >&2
          echo "${leaked_rt}" >&2
          exit 1
        fi
        echo "  [OK] No leaked compiler-rt/emutls exports: ${so}"
        strong_new="$("${NDK_BIN}/llvm-nm" -D --undefined-only "${so}" | awk '$1 == "U" && $2 ~ /@LIBC_(P|Q|R|S|T|U|V|W|X)$/' || true)"
        if [[ -n "${strong_new}" ]]; then
          echo "FAIL: ${so} has strong post-API-24 undefined symbols:" >&2
          echo "${strong_new}" >&2
          exit 1
        fi
        echo "  [OK] No strong post-API-24 undefined symbols: ${so}"
      fi
    done
  fi
fi

if [[ -f /workspace/tools/test_dpkg_ghostty.sh ]]; then
  echo "==> Running native C dpkg-ghostty end-to-end test suite"
  bash /workspace/tools/test_dpkg_ghostty.sh
fi

if [[ -f /workspace/tools/test_ghostty_compat.sh ]]; then
  echo "==> Running native C libghostty-compat.so LD_PRELOAD test suite"
  bash /workspace/tools/test_ghostty_compat.sh
fi

if [[ -f /workspace/tools/test_ghostty_api.sh ]]; then
  echo "==> Running native C ghostty-api IPC test suite"
  bash /workspace/tools/test_ghostty_api.sh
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
