#!/usr/bin/env bash
set -euo pipefail

# Builds libghostty-vt.a and headers from pinned ghostty-org/ghostty source using Zig + Android NDK.
GHOSTTY_COMMIT="${GHOSTTY_COMMIT:-82796d8c6056bde6fd4e9b95101488a13378caa6}"
ZIG_VERSION="${ZIG_VERSION:-0.17.0}"
API_LEVEL="${API_LEVEL:-24}"
OPTIMIZE="${OPTIMIZE:-ReleaseFast}"
GHOSTTY_ABIS="${GHOSTTY_ABIS:-arm64-v8a armeabi-v7a x86_64}"

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
WORKSPACE_DIR="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
CACHE_DIR="${WORKSPACE_DIR}/.cache"
OUT_ROOT="${WORKSPACE_DIR}/build-src/terminal-emulator/src/main/cpp/third_party/ghostty-vt"
GHOSTTY_DIR="${CACHE_DIR}/ghostty"
ZIG_DIR="${CACHE_DIR}/zig-x86_64-linux-${ZIG_VERSION}"
ZIG="${ZIG_DIR}/zig"

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_HOME:-/opt/android-sdk-linux}/ndk/27.3.13750724}"

mkdir -p "${CACHE_DIR}"

if [[ ! -x "${ZIG}" ]]; then
  echo "==> Downloading Zig ${ZIG_VERSION}"
  curl -fsSL "https://ziglang.org/download/${ZIG_VERSION}/zig-x86_64-linux-${ZIG_VERSION}.tar.xz" \
    | tar -xJ -C "${CACHE_DIR}"
fi
"${ZIG}" version

if [[ ! -d "${GHOSTTY_DIR}/.git" ]]; then
  echo "==> Cloning ghostty-org/ghostty (${GHOSTTY_COMMIT})"
  git init "${GHOSTTY_DIR}"
  git -C "${GHOSTTY_DIR}" remote add origin https://github.com/ghostty-org/ghostty.git
  git -C "${GHOSTTY_DIR}" fetch --depth 1 origin "${GHOSTTY_COMMIT}"
  git -C "${GHOSTTY_DIR}" checkout FETCH_HEAD
fi

build_abi() {
  local abi="$1"
  local target=""
  case "${abi}" in
    arm64-v8a)   target="aarch64-linux-android.${API_LEVEL}" ;;
    armeabi-v7a) target="arm-linux-androideabi.${API_LEVEL}" ;;
    x86)         target="x86-linux-android.${API_LEVEL}" ;;
    x86_64)      target="x86_64-linux-android.${API_LEVEL}" ;;
    *)
      echo "Unknown ABI: ${abi}" >&2
      exit 1
      ;;
  esac

  local dest="${OUT_ROOT}/${abi}"
  echo "==> Building libghostty-vt for ${abi} (${target}, ${OPTIMIZE}) -> ${dest}"
  rm -rf "${dest}"
  mkdir -p "${dest}"
  (
    cd "${GHOSTTY_DIR}"
    "${ZIG}" build \
      -Demit-lib-vt \
      -Dtarget="${target}" \
      -Dcpu=baseline \
      -Doptimize="${OPTIMIZE}" \
      --prefix "${dest}"
  )
  ls -lh "${dest}/lib/libghostty-vt.a"
}

for abi in ${GHOSTTY_ABIS}; do
  build_abi "${abi}"
done

echo "==> Built libghostty-vt for: ${GHOSTTY_ABIS}"
