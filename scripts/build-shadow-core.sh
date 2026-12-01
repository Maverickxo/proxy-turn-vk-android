#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_DIR="$ROOT_DIR/shadow_core"
ABI="${1:-arm64-v8a}"
API_LEVEL="${ANDROID_NATIVE_API_LEVEL:-28}"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"

case "$(uname -s)" in
  Linux) HOST_TAG="linux-x86_64" ;;
  Darwin) HOST_TAG="darwin-x86_64" ;;
  *) echo "Unsupported NDK host: $(uname -s)" >&2; exit 1 ;;
esac

case "$ABI" in
  arm64-v8a) GOARCH="arm64"; CLANG_PREFIX="aarch64-linux-android" ;;
  armeabi-v7a) GOARCH="arm"; CLANG_PREFIX="armv7a-linux-androideabi" ;;
  x86_64) GOARCH="amd64"; CLANG_PREFIX="x86_64-linux-android" ;;
  *) echo "Unsupported ABI: $ABI" >&2; exit 1 ;;
esac

if [[ -z "$NDK_DIR" && -f "$ROOT_DIR/local.properties" ]]; then
  SDK_DIR="$(grep -E '^sdk\.dir=' "$ROOT_DIR/local.properties" | head -n1 | cut -d= -f2- || true)"
  if [[ -n "$SDK_DIR" ]]; then
    NDK_DIR="$(find "$SDK_DIR/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n1 || true)"
  fi
fi

if [[ -z "$NDK_DIR" ]]; then
  SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
  if [[ -n "$SDK_DIR" ]]; then
    NDK_DIR="$(find "$SDK_DIR/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n1 || true)"
  fi
fi

if [[ -z "$NDK_DIR" ]]; then
  echo "NDK not found" >&2
  exit 1
fi

CC="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin/${CLANG_PREFIX}${API_LEVEL}-clang"
OUT_DIR="$ROOT_DIR/app/src/main/jniLibs/$ABI"
mkdir -p "$OUT_DIR"

echo "Building shared Shadow Link core for $ABI"
(
  cd "$CORE_DIR"
  GOOS=android GOARCH="$GOARCH" CGO_ENABLED=1 CC="$CC" \
    go build -trimpath -ldflags='-s -w -checklinkname=0' \
    -o "$OUT_DIR/libshadowcore.so" ./cmd/shadow-client
)
