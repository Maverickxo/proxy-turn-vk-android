#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$PROJECT_ROOT/app/build/outputs/apk/release/app-arm64-v8a-release.apk}"
EXPECTED_PACKAGE="${EXPECTED_PACKAGE:-net.shadowlink.client}"
EXPECTED_VERSION="${EXPECTED_VERSION:-1.6.4-shadowlink.47}"
EXPECTED_CODE="${EXPECTED_CODE:-101}"
DEVICE_SERIAL="${DEVICE_SERIAL:-RFCX716P5JY}"

[[ -f "$APK" ]] || { echo "APK not found: $APK" >&2; exit 2; }
AAPT="${AAPT:-${ANDROID_HOME:?ANDROID_HOME is required}/build-tools/35.0.0/aapt}"
APKSIGNER="${APKSIGNER:-${ANDROID_HOME:?ANDROID_HOME is required}/build-tools/35.0.0/apksigner}"

BADGING="$($AAPT dump badging "$APK")"
PACKAGE_LINE="$(printf '%s\n' "$BADGING" | head -n1)"
EXPECTED_LINE="package: name='$EXPECTED_PACKAGE' versionCode='$EXPECTED_CODE' versionName='$EXPECTED_VERSION'"
[[ "$PACKAGE_LINE" == "$EXPECTED_LINE"* ]] || {
  echo "Unexpected APK identity:" >&2
  echo "$PACKAGE_LINE" >&2
  exit 1
}

VERIFY="$($APKSIGNER verify --verbose "$APK")"
printf '%s\n' "$VERIFY" | grep -q 'Verified using v2 scheme (APK Signature Scheme v2): true'
SHA256="$(shasum -a 256 "$APK" | awk '{print $1}')"
printf 'APK=%s\nSHA256=%s\n%s\n' "$APK" "$SHA256" "$PACKAGE_LINE"

if command -v adb >/dev/null 2>&1 && adb -s "$DEVICE_SERIAL" get-state >/dev/null 2>&1; then
  INSTALLED="$(adb -s "$DEVICE_SERIAL" shell dumpsys package "$EXPECTED_PACKAGE")"
  printf '%s\n' "$INSTALLED" | grep -q "versionCode=$EXPECTED_CODE"
  printf '%s\n' "$INSTALLED" | grep -q "versionName=$EXPECTED_VERSION"
  printf '%s\n' "$INSTALLED" | grep -q 'firstInstallTime='
  INSTALLED_APK_PATH="$(printf '%s\n' "$INSTALLED" | sed -n 's#^\s*codePath=\([^ ]*\).*#\1#p' | head -n1)"
  if [[ -z "$INSTALLED_APK_PATH" ]]; then
    INSTALLED_APK_PATH="$(adb -s "$DEVICE_SERIAL" shell pm path "$EXPECTED_PACKAGE" | sed -n 's/^package://p' | head -n1 | tr -d '\r')"
  fi
  [[ -n "$INSTALLED_APK_PATH" ]] || { echo "Unable to locate installed base.apk" >&2; exit 1; }
  INSTALLED_COPY="${TMPDIR:-/tmp}/shadowlink-installed-${DEVICE_SERIAL}.apk"
  adb -s "$DEVICE_SERIAL" pull -q "$INSTALLED_APK_PATH" "$INSTALLED_COPY"
  INSTALLED_SHA256="$(shasum -a 256 "$INSTALLED_COPY" | awk '{print $1}')"
  [[ "$INSTALLED_SHA256" == "$SHA256" ]] || {
    echo "Installed APK SHA-256 differs: $INSTALLED_SHA256 != $SHA256" >&2
    exit 1
  }
  echo "DEVICE=$DEVICE_SERIAL installed version and SHA-256 match"
else
  echo "DEVICE=$DEVICE_SERIAL unavailable (artifact checks passed)"
fi
