#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

adb=adb
if [[ -x platform-tools/adb.exe ]]; then
    adb=./platform-tools/adb.exe
elif [[ -x platform-tools/adb ]]; then
    adb=./platform-tools/adb
fi
lib=app/src/main/jniLibs/arm64-v8a/libslipstream_bridge.so
if [[ ! -f "$lib" ]] || [[ -n "$(find native/core/src native/bridge/src native/{core/,bridge/,}Cargo.toml native/Cargo.lock -newer "$lib" -print -quit)" ]]; then
    echo "Rebuild the ARM64 bridge before installing: bash scripts/build-native.sh" >&2
    exit 1
fi

TIMEFORMAT='Build: %3Rs'
time ./gradlew :app:assembleDebug --console=plain "$@"
TIMEFORMAT='Install: %3Rs'
time "$adb" -d install -r app/build/outputs/apk/debug/app-debug.apk
TIMEFORMAT='Launch: %3Rs'
time "$adb" -d shell am start -W -n dev.rlow.slipstream/.MainActivity -a android.intent.action.MAIN
