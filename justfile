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

# Real device parser checks: install in place, never uninstall/clear application data.
# Use this instead of connectedDebugAndroidTest on a phone with a pairing profile.
test-bootstrap device:
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.BootstrapInputTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner

# Separate instrumented-test identities; preserve the user's pairing profile.
test-reconnect-trust device:
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.ReconnectTrustRequirementTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner

# Durable routing/intention and reset regressions in separately named test profiles.
test-recovery device:
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.RecoveryMetadataStoreTest,org.kryptopass.android.pairing.ReconnectTrustRequirementTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner

# Internet QR parser and migration checks, plus isolated recovery/trust regressions.
# Installs in place; never uninstall or clear the normal application profile.
test-internet device:
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.WebRtcSdpPolicyTest,org.kryptopass.android.pairing.InternetBootstrapTest,org.kryptopass.android.pairing.RecoveryMetadataStoreTest,org.kryptopass.android.pairing.ReconnectTrustRequirementTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner

# TURN wire-contract checks with synthetic values; never touches pairing identities.
test-turn device:
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.TurnCredentialClientTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner
