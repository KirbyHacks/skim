$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location (Join-Path $root "native")
try {
    cargo ndk -t arm64-v8a -o ../app/src/main/jniLibs build --release -p slipstream-bridge
} finally {
    Pop-Location
}
