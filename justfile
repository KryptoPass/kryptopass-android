set shell := ["bash", "-euc"]

_default:
    @just --list

# Prepara o valida la clave pública sintética de Sync en la caché privada local.
prepare-synthetic-sync-fixture:
    python3 scripts/prepare_synthetic_sync_fixture.py

build:
    ./gradlew assembleDebug

install device:
    adb -s {{ quote(device) }} install -r -d app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.android.preview/org.kryptopass.android.MainActivity

preview device: build
    just install {{ quote(device) }}

# Explicit fresh round: back up Desktop, clear both app profiles and reinstall Android.
fresh device:
    bash scripts/fresh.sh {{ quote(device) }}

test:
    ./gradlew test

# Reejecuta las suites del backend aunque Gradle tenga resultados en caché.
test-backend:
    ./gradlew :core-protocol:test --rerun :sync-core:test --rerun :pairing-lab:test --rerun :device-core:test --rerun :openpgp-core:test --rerun :app:testDebugUnitTest --rerun

check:
    ./gradlew lintDebug

# Contrato Kotlin independiente de la UI y pruebas del backend nuevo.
check-protocol:
    ./gradlew :core-protocol:check

# Revisiones canónicas, codecs y convergencia Kotlin; sin activar la bóveda real.
test-sync:
    ./gradlew :sync-core:check

# Máquina de Sync negociado, sin depender de UI ni de una bóveda de usuario.
test-sync-session:
    ./gradlew :sync-core:test --tests '*.SyncSessionTest' --rerun

verify-sync-interop:
    #!/usr/bin/env bash
    set -euo pipefail
    sync_desktop_repo="$(realpath ../kryptopass-desktop)"
    just --justfile "$sync_desktop_repo/justfile" sync-interop-host
    sync_metadata="$(cargo metadata --manifest-path "$sync_desktop_repo/Cargo.toml" --no-deps --format-version 1)"
    sync_target="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["target_directory"])' <<< "$sync_metadata")"
    KP_RUST_SYNC_INTEROP_HOST="$sync_target/debug/examples/sync_interop" ./gradlew :sync-core:rustInteropTest --rerun
    KP_RUST_SYNC_INTEROP_HOST="$sync_target/debug/examples/sync_interop" ./gradlew :sync-core:sessionRustInteropTest --rerun

verify-sync:
    ./gradlew :core-protocol:check :sync-core:check :pairing-lab:check :device-core:check :openpgp-core:check :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseKotlin :app:mergeReleaseAssets

# Perfil SQLite aislado: instala sin limpiar ni desinstalar la app existente.
test-sync-storage device:
    #!/usr/bin/env bash
    set -euo pipefail
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    sync_test_output=$(adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.sync.SyncLedgerStorageTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$sync_test_output"
    sync_success_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$sync_test_output" =~ $sync_success_pattern || "$sync_test_output" == *'FAILURES!!!'* || "$sync_test_output" == *'INSTRUMENTATION_FAILED'* ]]; then
        exit 1
    fi

test-security:
    ./gradlew :core-protocol:test :pairing-lab:test :app:testDebugUnitTest

verify-security:
    ./gradlew :core-protocol:check :pairing-lab:check :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# Real OpenPGP interoperability uses synthetic keys in isolated GnuPG homes.
verify-local-vault:
    ./gradlew :core-protocol:check :pairing-lab:check :device-core:check :openpgp-core:check :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:compileReleaseKotlin

# Privacy policy, recovery and SDP regression checks; no changes to device settings.
verify-network-privacy:
    ./gradlew :core-protocol:check :pairing-lab:check :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseKotlin

# Installs in place and runs isolated policy/routing regressions, preserving the user's trust/vault.
test-network-privacy device:
    #!/usr/bin/env bash
    set -euo pipefail
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    privacy_output=$(adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.DebugNetworkPrivacyPolicyTest,org.kryptopass.android.pairing.RecoveryMetadataStoreTest,org.kryptopass.android.pairing.WebRtcSdpPolicyTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$privacy_output"
    privacy_success_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$privacy_output" =~ $privacy_success_pattern || "$privacy_output" == *'FAILURES!!!'* || "$privacy_output" == *'INSTRUMENTATION_FAILED'* ]]; then
        exit 1
    fi

# In-place installation; test contexts and fake AEAD keys never touch normal vault/pairing data.
test-local-vault device:
    #!/usr/bin/env bash
    set -euo pipefail
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    vault_test_output=$(adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.vault.LocalVaultStorageTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$vault_test_output"
    vault_success_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$vault_test_output" =~ $vault_success_pattern || "$vault_test_output" == *'FAILURES!!!'* || "$vault_test_output" == *'INSTRUMENTATION_FAILED'* ]]; then
        exit 1
    fi

# Ciphertext vault adapters, migration and session recovery in isolated Android stores.
test-vault-sync device:
    #!/usr/bin/env bash
    set -euo pipefail
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    vault_sync_output=$(adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.vault.LocalVaultStorageTest,org.kryptopass.android.vault.SyncedVaultRepositoryTest,org.kryptopass.android.sync.SyncSessionStorageTest,org.kryptopass.android.sync.SyntheticSyncOptInTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$vault_sync_output"
    vault_sync_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$vault_sync_output" =~ $vault_sync_pattern || "$vault_sync_output" == *'FAILURES!!!'* || "$vault_sync_output" == *'INSTRUMENTATION_FAILED'* ]]; then exit 1; fi

# Prueba real Kotlin JVM ↔ Snow Rust; falla si el host no puede compilar o arrancar.
verify-desktop-pairing:
    #!/usr/bin/env bash
    set -euo pipefail
    desktop_repo="$(realpath ../kryptopass-desktop)"
    cargo build --manifest-path "$desktop_repo/Cargo.toml" -p kp-pairing-lab --bin pairing-interop-host
    metadata="$(cargo metadata --manifest-path "$desktop_repo/Cargo.toml" --no-deps --format-version 1)"
    target_path="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["target_directory"])' <<< "$metadata")"
    just test-desktop-pairing "$target_path/debug/pairing-interop-host"

# Prueba un host ya compilado sin competir con otros builds del workspace Rust.
test-desktop-pairing host:
    KP_RUST_INTEROP_HOST={{ quote(host) }} ./gradlew :pairing-lab:desktopInteropTest --rerun

# Suite completa en un emulador elegido; no usa connectedDebugAndroidTest,
# que puede seleccionar otros dispositivos y desinstalar la aplicación.
test-emulator device='emulator-5554':
    #!/usr/bin/env bash
    set -euo pipefail
    emulator_serial={{ quote(device) }}
    if [[ "$emulator_serial" != emulator-* ]] || [[ "$(adb -s "$emulator_serial" shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
        printf '%s\n' 'Esta receta requiere un emulador Android arrancado.' >&2
        exit 1
    fi
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s "$emulator_serial" install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s "$emulator_serial" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    emulator_output=$(adb -s "$emulator_serial" shell am instrument -w org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$emulator_output"
    emulator_success_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$emulator_output" =~ $emulator_success_pattern || "$emulator_output" == *'FAILURES!!!'* || "$emulator_output" == *'INSTRUMENTATION_FAILED'* ]]; then
        exit 1
    fi

test-pairing-emulator device='emulator-5554':
    just test-emulator {{ quote(device) }}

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

# Synthetic transfer receive state machine; local generated fixtures, isolated stores.
test-synthetic-key-transfer device='emulator-5554':
    #!/usr/bin/env bash
    set -euo pipefail
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    transfer_output=$(adb -s {{ quote(device) }} shell am instrument -w -e class org.kryptopass.android.pairing.SyntheticKeyTransferReceiverTest org.kryptopass.android.preview.test/androidx.test.runner.AndroidJUnitRunner)
    printf '%s\n' "$transfer_output"
    transfer_success_pattern='OK \([1-9][0-9]* tests?\)'
    if [[ ! "$transfer_output" =~ $transfer_success_pattern || "$transfer_output" == *'FAILURES!!!'* || "$transfer_output" == *'INSTRUMENTATION_FAILED'* ]]; then exit 1; fi
