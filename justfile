set shell := ["bash", "-euc"]

_default:
    @just --list

build:
    ./gradlew assembleDebug

install device:
    adb -s {{ quote(device) }} install -r -d app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.android.preview/org.kryptopass.android.MainActivity

preview device: build
    just install {{ quote(device) }}

test:
    ./gradlew test

check:
    ./gradlew lintDebug

# Contrato Kotlin independiente de la UI y pruebas del backend nuevo.
check-protocol:
    ./gradlew :core-protocol:check

test-security:
    ./gradlew :core-protocol:test :pairing-lab:test :app:testDebugUnitTest

verify-security:
    ./gradlew :core-protocol:check :pairing-lab:check :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# Prueba real Kotlin JVM ↔ Snow Rust; falla si el host no puede compilar o arrancar.
verify-desktop-pairing:
    #!/usr/bin/env bash
    set -euo pipefail
    desktop_repo="$(realpath ../kryptopass-desktop)"
    cargo build --manifest-path "$desktop_repo/Cargo.toml" -p kp-pairing-lab --bin pairing-interop-host
    metadata="$(cargo metadata --manifest-path "$desktop_repo/Cargo.toml" --no-deps --format-version 1)"
    target_path="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["target_directory"])' <<< "$metadata")"
    KP_RUST_INTEROP_HOST="$target_path/debug/pairing-interop-host" ./gradlew :pairing-lab:desktopInteropTest --rerun-tasks

test-pairing-emulator:
    ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest

clean:
    ./gradlew clean
