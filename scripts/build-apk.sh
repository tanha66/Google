#!/usr/bin/env bash
#
# Builds the debug APK. If the core is missing it is built first.
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ ! -f app/libs/libbox.aar ]]; then
    echo "==> libbox.aar not found, building the core"
    ./scripts/build-libbox.sh
fi

if [[ -x ./gradlew ]]; then
    ./gradlew :app:assembleDebug "$@"
else
    gradle :app:assembleDebug "$@"
fi

echo
echo "APK(s):"
ls -lh app/build/outputs/apk/debug/*.apk || true
