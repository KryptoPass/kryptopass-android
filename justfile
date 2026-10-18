set shell := ["bash", "-euc"]

_default:
    @just --list

build:
    ./gradlew assembleDebug

install device:
    adb -s {{ quote(device) }} install -r app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.android.preview/org.kryptopass.android.MainActivity

preview device: build
    just install {{ quote(device) }}

test:
    ./gradlew test

check:
    ./gradlew lintDebug

clean:
    ./gradlew clean
