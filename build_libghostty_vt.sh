#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
GHOSTTY_DIR="${GHOSTTY_DIR:-$SCRIPT_DIR/ghostty}"
OUT_DIR="${OUT_DIR:-$SCRIPT_DIR/out}"
ZIG="${ZIG:-$SCRIPT_DIR/toolchain/zig-x86_64-linux-0.17.0/zig}"
API_LEVEL="${API_LEVEL:-24}"
OPTIMIZE="${OPTIMIZE:-ReleaseFast}"

# pkg/android-ndk/build.zig reads ANDROID_NDK_HOME (or falls back to ANDROID_HOME/ndk/<latest>).
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-/home/batuhantrkgl/Android/Sdk/ndk/27.3.13750724}"

build_abi() {
  local abi="$1"
  local target="$2"
  local prefix="$OUT_DIR/$abi"

  echo "==> Building libghostty-vt for $abi ($target, $OPTIMIZE) -> $prefix"
  mkdir -p "$prefix"
  (
    cd "$GHOSTTY_DIR"
    "$ZIG" build \
      -Demit-lib-vt \
      -Dtarget="$target" \
      -Dcpu=baseline \
      -Doptimize="$OPTIMIZE" \
      --prefix "$prefix"
  )
}

build_abi "arm64-v8a" "aarch64-linux-android.${API_LEVEL}"
build_abi "x86_64" "x86_64-linux-android.${API_LEVEL}"

echo "==> Done. Outputs in $OUT_DIR/{arm64-v8a,x86_64}"
