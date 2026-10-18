set shell := ["bash", "-euc"]

_default:
    @just --list

build:
    ./tools/build_android.sh

install device:
    adb -s {{ quote(device) }} install -r build/android/android-build/build/outputs/apk/debug/android-build-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.android.preview/org.kryptopass.android.MainActivity

preview device: build
    just install {{ quote(device) }}

desktop:
    cmake -S . -B build/desktop -G Ninja -DCMAKE_BUILD_TYPE=Debug
    cmake --build build/desktop --parallel 4
    ./build/desktop/kryptopass-mobile
