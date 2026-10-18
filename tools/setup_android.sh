#!/usr/bin/env bash
# One-time local Qt/Kirigami SDK setup. No application tests.
set -euo pipefail
KP_SDK_HOME="${KP_SDK_HOME:-${HOME}/.local/share/kryptopass-qt}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${HOME}/Android/Sdk}"
export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_SDK_ROOT}/ndk/27.2.12479018}"
python3 -m venv "${KP_SDK_HOME}/tools"
"${KP_SDK_HOME}/tools/bin/pip" install 'aqtinstall==3.3.0'
"${KP_SDK_HOME}/tools/bin/aqt" install-qt linux desktop 6.10.3 linux_gcc_64 -O "${KP_SDK_HOME}" --archives qtbase qtdeclarative qtsvg qttools icu
"${KP_SDK_HOME}/tools/bin/aqt" install-qt linux desktop 6.10.3 linux_gcc_64 -O "${KP_SDK_HOME}" --modules qtshadertools --archives qtshadertools
"${KP_SDK_HOME}/tools/bin/aqt" install-qt all_os android 6.10.3 android_arm64_v8a -O "${KP_SDK_HOME}" --archives qtbase qtdeclarative qtsvg qttools
"${KP_SDK_HOME}/tools/bin/aqt" install-qt all_os android 6.10.3 android_arm64_v8a -O "${KP_SDK_HOME}" --modules qtshadertools --archives qtshadertools
if [[ ! -d "${KP_SDK_HOME}/sources/kirigami" ]]; then
    git clone --depth 1 --branch v6.20.0 https://invent.kde.org/frameworks/kirigami.git "${KP_SDK_HOME}/sources/kirigami"
fi
"${KP_SDK_HOME}/6.10.3/android_arm64_v8a/bin/qt-cmake" \
    -S "${KP_SDK_HOME}/sources/kirigami" -B "${KP_SDK_HOME}/build-kirigami" -G Ninja \
    -DQT_HOST_PATH="${KP_SDK_HOME}/6.10.3/gcc_64" \
    -DCMAKE_INSTALL_PREFIX="${KP_SDK_HOME}/kirigami-android" \
    -DECM_DIR="${ECM_DIR:-/usr/share/ECM/cmake}" \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF -DBUILD_EXAMPLES=OFF -DDESKTOP_ENABLED=OFF
cmake --build "${KP_SDK_HOME}/build-kirigami" --parallel 4
cmake --install "${KP_SDK_HOME}/build-kirigami"
