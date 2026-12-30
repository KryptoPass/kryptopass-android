set shell := ["bash", "-euc"]

_default:
    @just --list

build:
    ./gradlew :app:assembleDebug

# También falla si a un texto le falta un idioma: cada módulo con textos se revisa por su lado.
check:
    ./gradlew :app:lintDebug :screens:lintDebug :kp-connection:lintDebug :kp-qr-scanner:lintDebug

install device:
    adb -s {{ quote(device) }} install -r -d app/build/outputs/apk/debug/app-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.android.preview/org.kryptopass.android.MainActivity

preview device: build
    just install {{ quote(device) }}

# Galería del sistema de diseño y demo de las pantallas con datos inventados: app aparte.
gallery device:
    ./gradlew :design-gallery:assembleDebug
    adb -s {{ quote(device) }} install -r workspace/design-gallery/build/outputs/apk/debug/design-gallery-debug.apk
    adb -s {{ quote(device) }} shell am start -n org.kryptopass.design.gallery/.GalleryActivity

# Todos los tests que no necesitan un teléfono.
test:
    ./gradlew test --continue
