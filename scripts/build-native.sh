#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/native"
cargo ndk -t arm64-v8a -o ../app/src/main/jniLibs build --release -p slipstream-bridge
