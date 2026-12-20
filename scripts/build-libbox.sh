#!/usr/bin/env bash
#
# Builds the sing-box mobile core (libbox.aar) and copies it to app/libs.
#
# Requirements:
#   * Go 1.26+            (https://go.dev/dl)
#   * JDK 17              (JAVA_HOME must point at it)
#   * Android SDK         (ANDROID_HOME / ANDROID_SDK_ROOT)
#   * Android NDK r28     (inside the SDK, or ANDROID_NDK_HOME)
#
set -euo pipefail

SING_BOX_VERSION="${SING_BOX_VERSION:-v1.14.10}"
GOMOBILE_VERSION="${GOMOBILE_VERSION:-v0.1.13}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${ROOT}/.core"
CORE="${WORK}/sing-box"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" ]]; then
    echo "error: ANDROID_HOME (or ANDROID_SDK_ROOT) is not set" >&2
    exit 1
fi
export ANDROID_HOME="$SDK"

# sing-box's build script only looks for this file to find the SDK.
mkdir -p "$SDK/licenses"
if [[ ! -f "$SDK/licenses/android-sdk-license" ]]; then
    printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n' >"$SDK/licenses/android-sdk-license"
fi

command -v go >/dev/null 2>&1 || { echo "error: go is not installed" >&2; exit 1; }
command -v java >/dev/null 2>&1 || { echo "error: java is not installed" >&2; exit 1; }

mkdir -p "$WORK"
if [[ ! -d "$CORE/.git" ]]; then
    git clone --depth 1 --branch "$SING_BOX_VERSION" \
        https://github.com/SagerNet/sing-box.git "$CORE"
fi

cd "$CORE"
export PATH="$PATH:$(go env GOPATH)/bin"

if ! command -v gomobile >/dev/null 2>&1 || ! command -v gobind >/dev/null 2>&1; then
    echo "==> installing gomobile ${GOMOBILE_VERSION}"
    go install "github.com/sagernet/gomobile/cmd/gomobile@${GOMOBILE_VERSION}"
    go install "github.com/sagernet/gomobile/cmd/gobind@${GOMOBILE_VERSION}"
fi

echo "==> building libbox.aar (sing-box ${SING_BOX_VERSION})"
go run ./cmd/internal/build_libbox -target android

mkdir -p "$ROOT/app/libs"
cp libbox.aar "$ROOT/app/libs/libbox.aar"
echo "==> app/libs/libbox.aar is ready"
