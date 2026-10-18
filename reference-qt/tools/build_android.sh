#!/usr/bin/env bash
set -euo pipefail
KP_PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KP_QT_ROOT="${KP_QT_ROOT:-${HOME}/.local/share/kryptopass-qt/6.10.3}"
KP_KIRIGAMI_PREFIX="${KP_KIRIGAMI_PREFIX:-${HOME}/.local/share/kryptopass-qt/kirigami-android}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${HOME}/Android/Sdk}"
export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_SDK_ROOT}/ndk/27.2.12479018}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}"
"${KP_QT_ROOT}/android_arm64_v8a/bin/qt-cmake" -S "${KP_PROJECT_ROOT}" -B "${KP_PROJECT_ROOT}/build/android" -G Ninja \
    -DCMAKE_BUILD_TYPE=Debug \
    -DQT_HOST_PATH="${KP_QT_ROOT}/gcc_64" \
    -DCMAKE_PREFIX_PATH="${KP_KIRIGAMI_PREFIX}" \
    -DQT_ADDITIONAL_PACKAGES_PREFIX_PATH="${KP_KIRIGAMI_PREFIX}" \
    -DQML_IMPORT_PATH="${KP_KIRIGAMI_PREFIX}/lib/qml"
cmake --build "${KP_PROJECT_ROOT}/build/android" --target apk --parallel 4
